package org.exoplatform.agenda.service;

import static org.junit.Assert.*;

import java.time.ZonedDateTime;
import java.util.List;

import org.apache.commons.codec.binary.StringUtils;
import org.junit.Test;

import org.exoplatform.agenda.model.*;
import org.exoplatform.agenda.plugin.RemoteProviderDefinitionPlugin;
import org.exoplatform.commons.persistence.impl.EntityManagerService;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.container.xml.ValueParam;

import io.meeds.commons.utils.StringEncryptedConverter;

public class AgendaRemoteEventServiceTest extends BaseAgendaEventTest {

  @Test
  public void testAddRemoteProviders() throws Exception { // NOSONAR
    InitParams params = new InitParams();
    ValueParam param = new ValueParam();
    param.setName("connectorName");
    param.setValue("remoteProviderTest");
    params.addParameter(param);

    param = new ValueParam();
    param.setName("connectorEnabled");
    param.setValue("false");
    params.addParameter(param);
    RemoteProviderDefinitionPlugin plugin = new RemoteProviderDefinitionPlugin(params);

    RemoteProvider addedRemoteProvider = agendaRemoteEventService.saveRemoteProviderPlugin(plugin);
    assertNotNull(addedRemoteProvider);
    assertTrue(addedRemoteProvider.getId() > 0);
    assertFalse(addedRemoteProvider.isEnabled());
    assertEquals("remoteProviderTest", addedRemoteProvider.getName());
  }

  @Test
  public void testGetAndSaveRemoteProviders() throws Exception { // NOSONAR
    List<RemoteProvider> remoteProviders = agendaRemoteEventService.getRemoteProviders();
    assertNotNull(remoteProviders);
    int initialisize = remoteProviders.size();

    RemoteProvider remoteProviderToSave = new RemoteProvider(0, "testProvider", "Client API Key", "client secret key", false, true);
    RemoteProvider remoteProviderSaved = agendaRemoteEventService.saveRemoteProvider(remoteProviderToSave);
    assertNotNull(remoteProviderSaved);
    assertTrue(remoteProviderSaved.getId() > 0);
    assertEquals(remoteProviderToSave.getName(), remoteProviderSaved.getName());
    assertEquals(remoteProviderToSave.isEnabled(), remoteProviderSaved.isEnabled());

    remoteProviders = agendaRemoteEventService.getRemoteProviders();
    assertNotNull(remoteProviders);
    assertEquals(initialisize + 1l, remoteProviders.size());
  }

  @Test
  public void testSaveRemoteProviderStatus() throws Exception { // NOSONAR
    RemoteProvider remoteProviderToSave = new RemoteProvider(0, "testProvider222", "Client API Key", "client secret key", false, true);
    RemoteProvider remoteProviderSaved = agendaRemoteEventService.saveRemoteProvider(remoteProviderToSave);
    assertNotNull(remoteProviderSaved);
    assertFalse(remoteProviderSaved.isEnabled());

    agendaRemoteEventService.saveRemoteProviderStatus(remoteProviderSaved.getName(), false, true);
    RemoteProvider remoteProvider = agendaRemoteEventService.getRemoteProviders()
                                                            .stream()
                                                            .filter(provider -> StringUtils.equals(provider.getName(),
                                                                                                   remoteProviderSaved.getName()))
                                                            .findFirst()
                                                            .orElse(null);
    assertNotNull(remoteProvider);
    assertFalse(remoteProvider.isEnabled()); // NOSONAR

    agendaRemoteEventService.saveRemoteProviderStatus(remoteProviderSaved.getName(), true, true);
    remoteProvider = agendaRemoteEventService.getRemoteProviders()
                                             .stream()
                                             .filter(provider -> StringUtils.equals(provider.getName(),
                                                                                    remoteProviderSaved.getName()))
                                             .findFirst()
                                             .orElse(null);
    assertNotNull(remoteProvider);
    assertTrue(remoteProvider.isEnabled()); // NOSONAR
  }

  @Test
  public void testSaveRemoteEvent() throws Exception { // NOSONAR
    ZonedDateTime start = ZonedDateTime.now().withNano(0);

    boolean allDay = false;

    long identityId1 = Long.parseLong(testuser1Identity.getId());

    Event event = newEventInstance(start, start, allDay);
    event = createEvent(event.clone(), identityId1, testuser5Identity);

    long eventId = event.getId();
    RemoteEvent remoteEvent = new RemoteEvent(0,
                                              eventId,
                                              identityId1,
                                              "remoteEventId",
                                              remoteProvider.getId(),
                                              remoteProvider.getName());

    RemoteEvent savedRemoteEvent = agendaRemoteEventService.saveRemoteEvent(eventId, remoteEvent, identityId1);
    assertNotNull(savedRemoteEvent);
    assertTrue(savedRemoteEvent.getId() > 0);
    assertEquals(remoteEvent.getEventId(), savedRemoteEvent.getEventId());
    assertEquals(remoteEvent.getIdentityId(), savedRemoteEvent.getIdentityId());
    assertEquals(remoteEvent.getRemoteId(), savedRemoteEvent.getRemoteId());
    assertEquals(remoteEvent.getRemoteProviderId(), savedRemoteEvent.getRemoteProviderId());
    assertEquals(remoteEvent.getRemoteProviderName(), savedRemoteEvent.getRemoteProviderName());

    agendaRemoteEventService.saveRemoteEvent(eventId, null, identityId1);

    RemoteEvent foundRemoteEvent = agendaRemoteEventService.findRemoteEvent(eventId, identityId1);
    assertNull(foundRemoteEvent);
  }

  @Test
  public void testFindRemoteEvent() throws Exception { // NOSONAR
    ZonedDateTime start = ZonedDateTime.now().withNano(0);
    boolean allDay = false;

    long identityId1 = Long.parseLong(testuser1Identity.getId());
    long identityId5 = Long.parseLong(testuser5Identity.getId());

    Event event = newEventInstance(start, start, allDay);
    event = createEvent(event.clone(), identityId1, testuser5Identity);

    long eventId = event.getId();
    RemoteEvent remoteEvent1 = new RemoteEvent(0,
                                               eventId,
                                               identityId1,
                                               "remoteEventId",
                                               remoteProvider.getId(),
                                               remoteProvider.getName());

    agendaRemoteEventService.saveRemoteEvent(remoteEvent1);
    agendaRemoteEventService.saveRemoteEvent(eventId, remoteEvent1, identityId5);

    RemoteEvent foundRemoteEvent1 = agendaRemoteEventService.findRemoteEvent(eventId, identityId1);
    assertNotNull(foundRemoteEvent1);

    RemoteEvent foundRemoteEvent5 = agendaRemoteEventService.findRemoteEvent(eventId, identityId5);
    assertNotNull(foundRemoteEvent5);

    assertNotEquals(foundRemoteEvent1.getId(), foundRemoteEvent5.getId());
  }

  @Test
  public void saveRemoteProviderApiKey() {
    Throwable exception1 = assertThrows(IllegalStateException.class, () -> agendaRemoteEventService.saveRemoteProviderApiKey(null, "key"));
    assertEquals("remoteProviderName is mandatory", exception1.getMessage());

    Throwable exception2 = assertThrows(IllegalStateException.class, () -> agendaRemoteEventService.saveRemoteProviderApiKey("notExistProvider", "key"));
    assertEquals("Remote provider not found with name notExistProvider", exception2.getMessage());

    RemoteProvider remoteProviderToSave = new RemoteProvider(0, "testProviderSecretKey", "Client API Key", "", true, true);
    agendaRemoteEventService.saveRemoteProvider(remoteProviderToSave);
    RemoteProvider remoteProvider = agendaRemoteEventService.saveRemoteProviderApiKey("testProviderSecretKey", "secret key");
    assertNotNull(remoteProvider);
    assertEquals("secret key", remoteProvider.getApiKey());
  }

  @Test
  public void testABlankSecretKeyKeepsTheStoredOne() {
    agendaRemoteEventService.saveRemoteProvider(new RemoteProvider(0, "keptSecretProvider", "key", "stored secret", true, true));

    for (String blank : new String[] { null, "", "   " }) {
      RemoteProvider answer = agendaRemoteEventService.saveRemoteProviderSecretKey("keptSecretProvider", blank);
      assertEquals("stored secret", answer.getSecretKey());
      assertEquals("stored secret", serverRead("keptSecretProvider").getSecretKey());
    }

    agendaRemoteEventService.saveRemoteProviderStatus("keptSecretProvider", false, true);
    agendaRemoteEventService.saveRemoteProviderApiKey("keptSecretProvider", "another key");
    assertEquals("stored secret", serverRead("keptSecretProvider").getSecretKey());

    agendaRemoteEventService.saveRemoteProviderSecretKey("keptSecretProvider", "new secret");
    assertEquals("new secret", serverRead("keptSecretProvider").getSecretKey());
  }

  @Test
  public void testSavingByIdACopyWithoutItsSecretKeepsTheStoredOne() {
    RemoteProvider saved = agendaRemoteEventService.saveRemoteProvider(new RemoteProvider(0,
                                                                                          "savedByIdProvider",
                                                                                          "key",
                                                                                          "stored secret",
                                                                                          true,
                                                                                          true));
    RemoteProvider copy = saved.withoutSecretKey();
    copy.setName("renamedProvider");
    copy.setApiKey("another key");

    agendaRemoteEventService.saveRemoteProvider(copy);

    assertEquals("stored secret", serverRead("renamedProvider").getSecretKey());
    assertEquals("another key", serverRead("renamedProvider").getApiKey());
    assertNull(copy.getSecretKey());
  }

  @Test
  public void testSavingByNameWithoutASecretKeepsTheStoredOne() {
    agendaRemoteEventService.saveRemoteProvider(new RemoteProvider(0, "savedByNameProvider", "key", "stored secret", true, true));

    agendaRemoteEventService.saveRemoteProvider(new RemoteProvider(0, "savedByNameProvider", "another key", " ", true, true));

    assertEquals("stored secret", serverRead("savedByNameProvider").getSecretKey());
    assertEquals("another key", serverRead("savedByNameProvider").getApiKey());
  }

  @Test
  public void testTheSecretIsStoredEncrypted() {
    RemoteProvider saved = agendaRemoteEventService.saveRemoteProvider(new RemoteProvider(0,
                                                                                          "encryptedSecretProvider",
                                                                                          "key",
                                                                                          "connector secret",
                                                                                          true,
                                                                                          true));

    restartTransaction();
    Object stored = container.getComponentInstanceOfType(EntityManagerService.class)
                             .getEntityManager()
                             .createNativeQuery("SELECT SECRET_KEY FROM EXO_AGENDA_REMOTE_PROVIDER WHERE AGENDA_PROVIDER_ID = "
                                 + saved.getId())
                             .getSingleResult();
    assertNotEquals("connector secret", stored);
    assertEquals("connector secret", StringEncryptedConverter.getCodec().decode((String) stored));
    assertEquals("connector secret", serverRead("encryptedSecretProvider").getSecretKey());
  }

  @Test
  public void testAProviderCopyWithoutItsSecret() {
    RemoteProvider provider = new RemoteProvider(1, "copiedProvider", "key", "a secret", true, true);
    assertFalse(provider.toString().contains("a secret"));

    RemoteProvider copy = provider.withoutSecretKey();
    assertNull(copy.getSecretKey());
    assertTrue(copy.isSecretKeyStored());
    assertTrue(copy.withoutSecretKey().isSecretKeyStored());
    assertEquals("key", copy.getApiKey());
    assertEquals("a secret", provider.getSecretKey());

    assertFalse(new RemoteProvider(1, "copiedProvider", "key", "", true, true).withoutSecretKey().isSecretKeyStored());
  }

  private RemoteProvider serverRead(String name) {
    return agendaRemoteEventService.getRemoteProviders()
                                   .stream()
                                   .filter(provider -> StringUtils.equals(provider.getName(), name))
                                   .findFirst()
                                   .orElseThrow();
  }
}
