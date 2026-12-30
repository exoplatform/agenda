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
package org.exoplatform.agenda.rest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

import javax.ws.rs.core.Response;

import org.junit.After;
import org.junit.Test;

import org.exoplatform.agenda.model.RemoteProvider;
import org.exoplatform.agenda.service.AgendaWebSocketService;
import org.exoplatform.agenda.service.BaseAgendaEventTest;
import org.exoplatform.commons.api.settings.SettingService;
import org.exoplatform.commons.api.settings.SettingValue;
import org.exoplatform.commons.api.settings.data.Context;
import org.exoplatform.commons.api.settings.data.Scope;
import org.exoplatform.commons.exception.ObjectNotFoundException;
import org.exoplatform.services.security.ConversationState;
import org.exoplatform.services.security.Identity;
import org.exoplatform.ws.frameworks.json.impl.JsonDefaultHandler;
import org.exoplatform.ws.frameworks.json.impl.JsonGeneratorImpl;
import org.exoplatform.ws.frameworks.json.impl.JsonParserImpl;
import org.exoplatform.ws.frameworks.json.value.JsonValue;

import lombok.SneakyThrows;

/**
 * What the agenda settings endpoints answer, read as the JSON the REST layer
 * writes from the returned objects.
 */
public class AgendaSettingsRestTest extends BaseAgendaEventTest {

  private static final String PROVIDER = "restProvider";

  private static final String SECRET   = "connector value";

  private static final String MARKER   = "unreadableMarker";

  @After
  @Override
  public void tearDown() throws ObjectNotFoundException {
    ConversationState.setCurrent(null);
    settingsService().remove(Context.USER.id(testuser1Identity.getId()), Scope.APPLICATION.id("Agenda"), "AgendaSettings");
    super.tearDown();
  }

  @Test
  public void testAnswersTellWhetherASecretIsStored() {
    agendaRemoteEventService.saveRemoteProvider(new RemoteProvider(0, PROVIDER, "api key", SECRET, true, true));
    AgendaSettingsRest rest = rest();

    signIn("testuser1");
    String settings = json(rest.getUserSettings().getEntity());
    assertStoredSecretTold(settings, providerOf(settings), SECRET);

    signIn("root1");
    String status = json(rest.saveRemoteProviderStatus(PROVIDER, false, true).getEntity());
    assertStoredSecretTold(status, parse(status), SECRET);

    String apiKey = json(rest.saveRemoteProviderApiKey(PROVIDER, "another api key").getEntity());
    assertStoredSecretTold(apiKey, parse(apiKey), SECRET);
    assertEquals("another api key", parse(apiKey).getElement("apiKey").getStringValue());

    String secretKey = json(rest.saveRemoteProviderSecretKey(PROVIDER, "new value").getEntity());
    assertStoredSecretTold(secretKey, parse(secretKey), "new value");
  }

  @Test
  public void testAnUnreadableStoredValueIsReported() {
    settingsService().set(Context.USER.id(testuser1Identity.getId()),
                          Scope.APPLICATION.id("Agenda"),
                          "AgendaSettings",
                          SettingValue.create("{\"remoteProviders\":[{\"name\":\"" + MARKER + "\""));
    AgendaSettingsRest rest = rest();
    signIn("testuser1");

    assertReported(rest.getUserSettings());
    assertReported(rest.saveUserTimeZoneSetting("Europe/Paris"));
    assertReported(rest.saveUserConnectorSettings(PROVIDER, "account"));
    assertReported(rest.deleteUserConnectorSettings(PROVIDER));
  }

  private AgendaSettingsRest rest() {
    return new AgendaSettingsRest(agendaUserSettingsService,
                                  agendaRemoteEventService,
                                  mock(AgendaWebSocketService.class),
                                  identityManager);
  }

  private SettingService settingsService() {
    return container.getComponentInstanceOfType(SettingService.class);
  }

  private void signIn(String userName) {
    ConversationState.setCurrent(new ConversationState(new Identity(userName)));
  }

  private void assertReported(Response response) {
    assertEquals(500, response.getStatus());
    assertNotNull(response.getEntity());
    assertFalse(String.valueOf(response.getEntity()).contains(MARKER));
  }

  private void assertStoredSecretTold(String json, JsonValue provider, String secret) {
    assertFalse(json, json.contains(secret));
    JsonValue secretKey = provider.getElement("secretKey");
    assertTrue(json, secretKey == null || secretKey.isNull());
    assertTrue(json, provider.getElement("secretKeyStored").getBooleanValue());
  }

  @SneakyThrows
  private String json(Object entity) {
    assertNotNull(entity);
    return new JsonGeneratorImpl().createJsonObject(entity).toString();
  }

  private JsonValue providerOf(String settings) {
    Iterator<JsonValue> providers = parse(settings).getElement("remoteProviders").getElements();
    while (providers.hasNext()) {
      JsonValue provider = providers.next();
      if (PROVIDER.equals(provider.getElement("name").getStringValue())) {
        return provider;
      }
    }
    throw new AssertionError("No provider " + PROVIDER + " in " + settings);
  }

  @SneakyThrows
  private JsonValue parse(String json) {
    JsonDefaultHandler handler = new JsonDefaultHandler();
    new JsonParserImpl().parse(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)), handler);
    return handler.getJsonObject();
  }
}
