/*
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License
 * as published by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <gnu.org/licenses>.
 */
package org.exoplatform.agenda.upgrade;

import static org.exoplatform.agenda.constant.UserSettingsCleanupOutcome.ALREADY_CLEAN;
import static org.exoplatform.agenda.constant.UserSettingsCleanupOutcome.CLEANED;
import static org.exoplatform.agenda.constant.UserSettingsCleanupOutcome.NOT_WRITTEN;
import static org.exoplatform.agenda.constant.UserSettingsCleanupOutcome.UNREADABLE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.After;
import org.junit.Test;

import org.exoplatform.agenda.constant.ReminderPeriodType;
import org.exoplatform.agenda.constant.UserSettingsCleanupOutcome;
import org.exoplatform.agenda.model.AgendaUserSettings;
import org.exoplatform.agenda.model.EventReminderParameter;
import org.exoplatform.agenda.model.RemoteProvider;
import org.exoplatform.agenda.service.BaseAgendaEventTest;
import org.exoplatform.commons.api.settings.SettingService;
import org.exoplatform.commons.api.settings.SettingValue;
import org.exoplatform.commons.api.settings.data.Context;
import org.exoplatform.commons.api.settings.data.Scope;
import org.exoplatform.commons.event.impl.EventManagerImpl;
import org.exoplatform.commons.exception.ObjectNotFoundException;
import org.exoplatform.commons.persistence.impl.EntityManagerService;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.container.xml.ValueParam;
import org.exoplatform.services.cache.CacheService;
import org.exoplatform.settings.cache.CacheSettingServiceImpl;
import org.exoplatform.settings.jpa.JPASettingServiceImpl;
import org.exoplatform.settings.jpa.dao.SettingContextDAO;
import org.exoplatform.settings.jpa.dao.SettingScopeDAO;
import org.exoplatform.settings.jpa.dao.SettingsDAO;

import io.meeds.commons.utils.StringEncryptedConverter;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityTransaction;

/**
 * The one-time step on the connectors' settings already stored, run on the test
 * database. The users' settings are written by the platform's own setting
 * service over its database storage: the test container keeps them in memory
 * only.
 */
public class ConnectorSettingsUpgradePluginTest extends BaseAgendaEventTest {

  private static final Scope    SCOPE            = Scope.APPLICATION.id("Agenda");

  private static final String   KEY              = "AgendaSettings";

  private static final String   PROVIDER         = "storedProvider";

  private static final String   UNREADABLE_VALUE = "{\"remoteProviders\":[{\"name\":\"" + PROVIDER + "\"";

  private static final String   CLEAN_VALUE      = "{\"timeZoneId\":\"Europe/Paris\",\"remoteProviders\":null}";

  private static final String[] USERS            = { "98495001", "98495002", "98495003", "98495004", "98495005" };

  private static final String   BROKEN_USER      = "98495006";

  private static final String   CLEAN_USER       = "98495007";

  private SettingService        storedSettings;

  @After
  @Override
  public void tearDown() throws ObjectNotFoundException {
    for (String user : USERS) {
      settingService().remove(Context.USER.id(user), SCOPE, KEY);
    }
    settingService().remove(Context.USER.id(BROKEN_USER), SCOPE, KEY);
    settingService().remove(Context.USER.id(CLEAN_USER), SCOPE, KEY);
    super.tearDown();
  }

  @Test
  public void testTheStoredSecretIsEncoded() {
    RemoteProvider provider = agendaRemoteEventService.saveRemoteProvider(new RemoteProvider(0,
                                                                                             "upgradedProvider",
                                                                                             "key",
                                                                                             "first value",
                                                                                             true,
                                                                                             true));
    storeSecret(provider.getId(), "connector value");
    assertEquals("connector value", storedSecret(provider.getId()));
    assertEquals("connector value", serverRead("upgradedProvider").getSecretKey());

    assertEquals(1, plugin(settingService()).encryptSecrets());

    String stored = storedSecret(provider.getId());
    assertNotEquals("connector value", stored);
    assertEquals("connector value", StringEncryptedConverter.getCodec().decode(stored));
    restartTransaction();
    assertEquals("connector value", serverRead("upgradedProvider").getSecretKey());

    assertEquals(0, plugin(settingService()).encryptSecrets());
    assertEquals(stored, storedSecret(provider.getId()));
  }

  @Test
  public void testTheUsersSettingsAreCleanedPageByPage() {
    ConnectorSettingsUpgradePlugin plugin = plugin(settingService());
    plugin.setPageSize(2);
    for (String user : USERS) {
      store(user, settingsWithProviders());
    }
    store(BROKEN_USER, UNREADABLE_VALUE);
    store(CLEAN_USER, CLEAN_VALUE);

    Map<UserSettingsCleanupOutcome, Integer> outcomes = plugin.cleanUsersSettings();
    assertEquals(Integer.valueOf(USERS.length), outcomes.get(CLEANED));
    assertEquals(Integer.valueOf(1), outcomes.get(UNREADABLE));
    assertEquals(Integer.valueOf(1), outcomes.get(ALREADY_CLEAN));
    assertEquals(Integer.valueOf(0), outcomes.get(NOT_WRITTEN));

    for (String user : USERS) {
      assertCleaned(user);
    }
    assertEquals(UNREADABLE_VALUE, stored(BROKEN_USER));
    assertEquals(CLEAN_VALUE, stored(CLEAN_USER));

    String cleaned = stored(USERS[0]);
    assertEquals(Integer.valueOf(0), plugin.cleanUsersSettings().get(CLEANED));
    assertEquals(cleaned, stored(USERS[0]));
  }

  @Test
  public void testAWriteRefusedAtEachAttemptLeavesTheStepToRunAgain() {
    for (String user : USERS) {
      store(user, settingsWithProviders());
    }
    SettingService failing = mock(SettingService.class, delegatesTo(settingService()));
    doReturn(false).when(failing).replace(argThat(context -> isOf(context, USERS[1])), any(), any(), any(), any());

    assertLeftToRunAgain(failing);

    // Three attempts in each of the two runs
    verify(failing, times(6)).replace(argThat(context -> isOf(context, USERS[1])), any(), any(), any(), any());
  }

  @Test
  public void testAWriteThatThrowsLeavesTheStepToRunAgain() {
    for (String user : USERS) {
      store(user, settingsWithProviders());
    }
    SettingService failing = mock(SettingService.class, delegatesTo(settingService()));
    doThrow(new IllegalStateException("write")).when(failing)
                                               .replace(argThat(context -> isOf(context, USERS[1])),
                                                        any(),
                                                        any(),
                                                        any(),
                                                        any());

    assertLeftToRunAgain(failing);
  }

  @Test
  public void testAReadThatFailsLeavesTheStepToRunAgain() {
    for (String user : USERS) {
      store(user, settingsWithProviders());
    }
    SettingService failing = mock(SettingService.class, delegatesTo(settingService()));
    doThrow(new IllegalStateException("read")).when(failing)
                                              .getFromStore(argThat(context -> isOf(context, USERS[1])), any(), any());

    assertLeftToRunAgain(failing);
  }

  @Test
  public void testARowWithNoValueIsUpToDate() {
    for (String user : USERS) {
      store(user, settingsWithProviders());
    }
    removeValue(USERS[1]);
    ConnectorSettingsUpgradePlugin plugin = plugin(settingService());

    Map<UserSettingsCleanupOutcome, Integer> outcomes = plugin.cleanUsersSettings();

    assertEquals(Integer.valueOf(1), outcomes.get(ALREADY_CLEAN));
    assertEquals(Integer.valueOf(USERS.length - 1), outcomes.get(CLEANED));
    assertEquals(Integer.valueOf(0), outcomes.get(NOT_WRITTEN));
    plugin.processUpgrade("7.2.0", "8.0.0");
  }

  @Test
  public void testASaveBetweenTheReadAndTheWriteIsKept() {
    for (String user : USERS) {
      store(user, settingsWithProviders());
    }
    AgendaUserSettings other = AgendaUserSettings.fromString(settingsWithProviders());
    other.setTimeZoneId("Europe/London");
    AtomicBoolean saved = new AtomicBoolean();
    SettingService concurrent = mock(SettingService.class, delegatesTo(settingService()));
    doAnswer(invocation -> {
      Context context = invocation.getArgument(0);
      if (saved.compareAndSet(false, true)) {
        settingService().set(context, SCOPE, KEY, SettingValue.create(other.toString()));
      }
      return settingService().replace(context, SCOPE, KEY, invocation.getArgument(3), invocation.getArgument(4));
    }).when(concurrent).replace(argThat(context -> isOf(context, USERS[1])), any(), any(), any(), any());

    Map<UserSettingsCleanupOutcome, Integer> outcomes = plugin(concurrent).cleanUsersSettings();

    assertEquals(Integer.valueOf(USERS.length), outcomes.get(CLEANED));
    assertEquals(Integer.valueOf(0), outcomes.get(NOT_WRITTEN));
    AgendaUserSettings settings = AgendaUserSettings.fromString(stored(USERS[1]));
    assertEquals("Europe/London", settings.getTimeZoneId());
    assertNull(settings.getRemoteProviders());
  }

  @Test
  public void testACutRunIsFinishedByTheNextOne() {
    for (String user : USERS) {
      store(user, settingsWithProviders());
    }
    SettingService cut = mock(SettingService.class, delegatesTo(settingService()));
    doThrow(new AssertionError("cut")).when(cut)
                                      .replace(argThat(context -> isOf(context, USERS[2])), any(), any(), any(), any());

    ConnectorSettingsUpgradePlugin plugin = plugin(cut);
    plugin.setPageSize(2);
    assertThrows(AssertionError.class, () -> plugin.processUpgrade("7.2.0", "8.0.0"));
    assertCleaned(USERS[1]);
    assertTrue(stored(USERS[2]).contains(PROVIDER));
    assertTrue(stored(USERS[4]).contains(PROVIDER));

    plugin(settingService()).processUpgrade("7.2.0", "8.0.0");
    for (String user : USERS) {
      assertCleaned(user);
    }
  }

  @Test
  public void testAStepThatFindsNoRowEnds() {
    ConnectorSettingsUpgradePlugin plugin = plugin(settingService());

    Map<UserSettingsCleanupOutcome, Integer> outcomes = plugin.cleanUsersSettings();

    for (UserSettingsCleanupOutcome outcome : UserSettingsCleanupOutcome.values()) {
      assertEquals(Integer.valueOf(0), outcomes.get(outcome));
    }
    // A new installation too: "0" is then the previous version
    assertTrue(plugin.shouldProceedToUpgrade("8.0.0", "0"));
    plugin.processUpgrade("0", "8.0.0");
  }

  /**
   * The settings of the second user can't be got or written: the others are
   * cleaned, the step fails, and a next run cleans the second user's.
   */
  private void assertLeftToRunAgain(SettingService failing) {
    Map<UserSettingsCleanupOutcome, Integer> outcomes = plugin(failing).cleanUsersSettings();
    assertEquals(Integer.valueOf(1), outcomes.get(NOT_WRITTEN));
    assertEquals(Integer.valueOf(USERS.length - 1), outcomes.get(CLEANED));
    assertThrows(IllegalStateException.class, () -> plugin(failing).processUpgrade("7.2.0", "8.0.0"));
    assertTrue(stored(USERS[1]).contains(PROVIDER));
    assertCleaned(USERS[0]);
    assertCleaned(USERS[4]);

    plugin(settingService()).processUpgrade("7.2.0", "8.0.0");
    assertCleaned(USERS[1]);
  }

  private boolean isOf(Context context, String user) {
    return context != null && user.equals(context.getId());
  }

  private void assertCleaned(String user) {
    String value = stored(user);
    assertFalse(value, value.contains(PROVIDER));
    AgendaUserSettings settings = AgendaUserSettings.fromString(value);
    assertNull(settings.getRemoteProviders());
    assertEquals("Europe/Paris", settings.getTimeZoneId());
    assertEquals(Collections.singletonList(new EventReminderParameter(5, ReminderPeriodType.DAY)), settings.getReminders());
  }

  private String settingsWithProviders() {
    AgendaUserSettings settings = new AgendaUserSettings();
    settings.setTimeZoneId("Europe/Paris");
    settings.setReminders(Collections.singletonList(new EventReminderParameter(5, ReminderPeriodType.DAY)));
    settings.setRemoteProviders(List.of(new RemoteProvider(1, PROVIDER, "key", null, true, true)));
    String value = settings.toString();
    assertTrue(value.contains(PROVIDER));
    return value;
  }

  private void store(String user, String value) {
    settingService().set(Context.USER.id(user), SCOPE, KEY, SettingValue.create(value));
  }

  private void removeValue(String user) {
    restartTransaction();
    EntityTransaction transaction = entityManager().getTransaction();
    transaction.begin();
    int rows = entityManager().createNativeQuery("UPDATE STG_SETTINGS SET VALUE = NULL WHERE CONTEXT_ID IN"
        + " (SELECT CONTEXT_ID FROM STG_CONTEXTS WHERE NAME = '" + user + "')").executeUpdate();
    transaction.commit();
    restartTransaction();
    assertEquals(1, rows);
  }

  private String stored(String user) {
    restartTransaction();
    return settingService().getFromStore(Context.USER.id(user), SCOPE, KEY).getValue().toString();
  }

  @SuppressWarnings("unchecked")
  private SettingService settingService() {
    if (storedSettings == null) {
      JPASettingServiceImpl jpaSettings = new JPASettingServiceImpl(new SettingsDAO(),
                                                                    new SettingContextDAO(),
                                                                    new SettingScopeDAO(),
                                                                    mock(EventManagerImpl.class),
                                                                    null);
      storedSettings = new CacheSettingServiceImpl(jpaSettings, container.getComponentInstanceOfType(CacheService.class));
    }
    return storedSettings;
  }

  private EntityManager entityManager() {
    return container.getComponentInstanceOfType(EntityManagerService.class).getEntityManager();
  }

  private String storedSecret(long providerId) {
    restartTransaction();
    return (String) entityManager().createNativeQuery("SELECT SECRET_KEY FROM EXO_AGENDA_REMOTE_PROVIDER"
        + " WHERE AGENDA_PROVIDER_ID = " + providerId).getSingleResult();
  }

  private void storeSecret(long providerId, String secret) {
    restartTransaction();
    EntityTransaction transaction = entityManager().getTransaction();
    transaction.begin();
    entityManager().createNativeQuery("UPDATE EXO_AGENDA_REMOTE_PROVIDER SET SECRET_KEY = '" + secret
        + "' WHERE AGENDA_PROVIDER_ID = " + providerId).executeUpdate();
    transaction.commit();
    restartTransaction();
  }

  private RemoteProvider serverRead(String name) {
    return agendaRemoteEventService.getRemoteProviders()
                                   .stream()
                                   .filter(provider -> name.equals(provider.getName()))
                                   .findFirst()
                                   .orElseThrow();
  }

  private ConnectorSettingsUpgradePlugin plugin(SettingService service) {
    InitParams params = new InitParams();
    ValueParam param = new ValueParam();
    param.setName("product.group.id");
    param.setValue("org.exoplatform.platform");
    params.addParameter(param);
    return new ConnectorSettingsUpgradePlugin(container.getComponentInstanceOfType(EntityManagerService.class), service, params);
  }
}
