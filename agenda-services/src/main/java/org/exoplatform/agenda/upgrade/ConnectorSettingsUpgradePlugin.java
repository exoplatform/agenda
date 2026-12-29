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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;

import org.exoplatform.agenda.constant.UserSettingsCleanupOutcome;
import org.exoplatform.agenda.service.AgendaUserSettingsServiceImpl;
import org.exoplatform.commons.api.settings.SettingService;
import org.exoplatform.commons.api.settings.SettingValue;
import org.exoplatform.commons.api.settings.data.Context;
import org.exoplatform.commons.persistence.impl.EntityManagerService;
import org.exoplatform.commons.upgrade.UpgradeProductPlugin;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;
import org.exoplatform.web.security.codec.AbstractCodec;
import org.exoplatform.ws.frameworks.json.impl.JsonDefaultHandler;
import org.exoplatform.ws.frameworks.json.impl.JsonException;
import org.exoplatform.ws.frameworks.json.impl.JsonParserImpl;
import org.exoplatform.ws.frameworks.json.value.JsonValue;
import org.exoplatform.ws.frameworks.json.value.impl.NullValue;

import io.meeds.common.ContainerTransactional;
import io.meeds.commons.utils.StringEncryptedConverter;

/**
 * Brings the connectors' settings already stored to their current form: the
 * secret of each connector encoded with the platform's codec, and the users'
 * stored agenda settings without the list of connectors, which the platform adds
 * at each read.
 * <p>
 * A second run changes nothing that a first one wrote. A value that can't be
 * read is left as it is and counted in the log.
 */
public class ConnectorSettingsUpgradePlugin extends UpgradeProductPlugin {

  private static final Log           LOG                  = ExoLogger.getExoLogger(ConnectorSettingsUpgradePlugin.class);

  private static final String        PROVIDERS            = "remoteProviders";

  /**
   * The writes of a user's settings tried, each over the value just read, before
   * they are counted as not written.
   */
  private static final int           WRITE_ATTEMPTS       = 3;

  /**
   * Native: the entity would give the decoded value, and Hibernate would write
   * nothing for an entity it sees unchanged.
   */
  private static final String        SELECT_SECRETS       = """
      SELECT AGENDA_PROVIDER_ID, SECRET_KEY FROM EXO_AGENDA_REMOTE_PROVIDER WHERE SECRET_KEY IS NOT NULL
      """;

  private static final String        UPDATE_SECRET        = """
      UPDATE EXO_AGENDA_REMOTE_PROVIDER SET SECRET_KEY = :secret WHERE AGENDA_PROVIDER_ID = :id AND SECRET_KEY = :stored
      """;

  /**
   * The users' agenda settings rows after a given one. Paged on the row's
   * identifier, which never changes, so that no row is skipped while others
   * are written.
   */
  private static final String        SELECT_SETTINGS_ROWS = """
      SELECT s.id, s.context.name FROM SettingsEntity s
       WHERE s.id > :lastId AND s.name = :settingName
         AND s.scope.name = :scopeName AND s.scope.type = :scopeType AND s.context.type = :contextType
       ORDER BY s.id
      """;

  private final EntityManagerService entityManagerService;

  private final SettingService       settingService;

  private int                        pageSize             = 100;

  public ConnectorSettingsUpgradePlugin(EntityManagerService entityManagerService,
                                        SettingService settingService,
                                        InitParams initParams) {
    super(initParams);
    this.entityManagerService = entityManagerService;
    this.settingService = settingService;
  }

  @Override
  public void processUpgrade(String oldVersion, String newVersion) {
    long startTime = System.currentTimeMillis();
    LOG.info("Start:: storing the agenda connectors' settings in their current form");
    int encrypted = encryptSecrets();
    Map<UserSettingsCleanupOutcome, Integer> settings = cleanUsersSettings();
    LOG.info("End:: {} connector secrets encrypted; users' agenda settings: {} updated, {} up to date,"
        + " {} unreadable and left as they are, {} not written, in {} ms",
             encrypted,
             settings.get(UserSettingsCleanupOutcome.CLEANED),
             settings.get(UserSettingsCleanupOutcome.ALREADY_CLEAN),
             settings.get(UserSettingsCleanupOutcome.UNREADABLE),
             settings.get(UserSettingsCleanupOutcome.NOT_WRITTEN),
             System.currentTimeMillis() - startTime);
    int notWritten = settings.get(UserSettingsCleanupOutcome.NOT_WRITTEN);
    if (notWritten > 0) {
      throw new IllegalStateException(notWritten + " agenda settings couldn't be written");
    }
  }

  /**
   * Encodes the stored secrets that the codec doesn't decode. A value it decodes
   * is left as it is.
   *
   * @return the number of secrets encoded
   */
  @ContainerTransactional(atomic = true)
  int encryptSecrets() {
    AbstractCodec codec = StringEncryptedConverter.getCodec();
    @SuppressWarnings("unchecked")
    List<Object[]> rows = entityManagerService.getEntityManager().createNativeQuery(SELECT_SECRETS).getResultList();
    int encrypted = 0;
    for (Object[] row : rows) {
      String stored = (String) row[1];
      if (StringUtils.isNotBlank(stored) && !isEncrypted(codec, stored)) {
        encrypted += entityManagerService.getEntityManager()
                                         .createNativeQuery(UPDATE_SECRET)
                                         .setParameter("secret", codec.encode(stored))
                                         .setParameter("id", ((Number) row[0]).longValue())
                                         .setParameter("stored", stored)
                                         .executeUpdate();
      }
    }
    return encrypted;
  }

  /**
   * Removes the list of connectors from the users' stored agenda settings, one
   * transaction per user.
   *
   * @return how many settings had each {@link UserSettingsCleanupOutcome}
   */
  Map<UserSettingsCleanupOutcome, Integer> cleanUsersSettings() {
    Map<UserSettingsCleanupOutcome, Integer> outcomes = new EnumMap<>(UserSettingsCleanupOutcome.class);
    for (UserSettingsCleanupOutcome outcome : UserSettingsCleanupOutcome.values()) {
      outcomes.put(outcome, 0);
    }
    long lastId = 0;
    List<Object[]> rows = nextRows(lastId);
    while (!rows.isEmpty()) {
      for (Object[] row : rows) {
        lastId = ((Number) row[0]).longValue();
        String identityId = (String) row[1];
        UserSettingsCleanupOutcome outcome;
        try {
          outcome = cleanUserSettings(identityId);
        } catch (Exception e) {
          // The exception's class only
          LOG.warn("The agenda settings of the identity {} couldn't be written: {}", identityId, e.getClass().getName());
          outcome = UserSettingsCleanupOutcome.NOT_WRITTEN;
        }
        outcomes.merge(outcome, 1, Integer::sum);
      }
      rows = nextRows(lastId);
    }
    return outcomes;
  }

  @ContainerTransactional
  List<Object[]> nextRows(long lastId) {
    return entityManagerService.getEntityManager()
                               .createQuery(SELECT_SETTINGS_ROWS, Object[].class)
                               .setParameter("lastId", lastId)
                               .setParameter("settingName", AgendaUserSettingsServiceImpl.AGENDA_USER_SETTING_KEY)
                               .setParameter("scopeName", AgendaUserSettingsServiceImpl.AGENDA_USER_SETTING_SCOPE.getId())
                               .setParameter("scopeType", AgendaUserSettingsServiceImpl.AGENDA_USER_SETTING_SCOPE.getName())
                               .setParameter("contextType", Context.USER.getName())
                               .setMaxResults(pageSize)
                               .getResultList();
  }

  @ContainerTransactional
  UserSettingsCleanupOutcome cleanUserSettings(String identityId) {
    try {
      for (int attempt = 0; attempt < WRITE_ATTEMPTS; attempt++) {
        String stored = readUserSettings(identityId);
        String cleaned;
        try {
          cleaned = withoutProviders(stored);
        } catch (Exception e) {
          LOG.warn("The agenda settings of the identity {} can't be read and are left as they are: {}",
                   identityId,
                   e.getClass().getName());
          return UserSettingsCleanupOutcome.UNREADABLE;
        }
        if (cleaned == null) {
          return UserSettingsCleanupOutcome.ALREADY_CLEAN;
        }
        // Writes over the value read only: after another save, read again
        if (settingService.replace(Context.USER.id(identityId),
                                   AgendaUserSettingsServiceImpl.AGENDA_USER_SETTING_SCOPE,
                                   AgendaUserSettingsServiceImpl.AGENDA_USER_SETTING_KEY,
                                   SettingValue.create(stored),
                                   SettingValue.create(cleaned))) {
          return UserSettingsCleanupOutcome.CLEANED;
        }
      }
      LOG.warn("The agenda settings of the identity {} kept changing and weren't written", identityId);
      return UserSettingsCleanupOutcome.NOT_WRITTEN;
    } finally {
      // The whole run shares one entity manager
      entityManagerService.getEntityManager().clear();
    }
  }

  void setPageSize(int pageSize) {
    this.pageSize = pageSize;
  }

  /**
   * Reads from the store: a read that can't be completed throws, and no cache is
   * filled with the settings of every user.
   */
  private String readUserSettings(String identityId) {
    SettingValue<?> value = settingService.getFromStore(Context.USER.id(identityId),
                                                        AgendaUserSettingsServiceImpl.AGENDA_USER_SETTING_SCOPE,
                                                        AgendaUserSettingsServiceImpl.AGENDA_USER_SETTING_KEY);
    return value == null || value.getValue() == null ? null : value.getValue().toString();
  }

  /**
   * @return the stored settings without the list of connectors, the rest as it
   *         was, or null when they hold none
   * @throws JsonException when the stored settings can't be read
   */
  private String withoutProviders(String stored) throws JsonException {
    if (StringUtils.isBlank(stored)) {
      return null;
    }
    JsonDefaultHandler handler = new JsonDefaultHandler();
    new JsonParserImpl().parse(new ByteArrayInputStream(stored.getBytes(StandardCharsets.UTF_8)), handler);
    JsonValue settings = handler.getJsonObject();
    JsonValue providers = settings.getElement(PROVIDERS);
    if (providers == null || providers.isNull() || (providers.isArray() && !providers.getElements().hasNext())) {
      return null;
    }
    settings.addElement(PROVIDERS, new NullValue());
    return settings.toString();
  }

  private boolean isEncrypted(AbstractCodec codec, String stored) {
    try {
      codec.decode(stored);
      return true;
    } catch (Exception e) {
      return false;
    }
  }
}
