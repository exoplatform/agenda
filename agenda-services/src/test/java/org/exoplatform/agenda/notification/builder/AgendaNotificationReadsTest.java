/*
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Affero General Public License
 * as published by the Free Software Foundation; either version 3
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, see<http://www.gnu.org/licenses/>.
 */
package org.exoplatform.agenda.notification.builder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.commons.lang3.RandomUtils;
import org.junit.After;
import org.junit.Test;

import org.exoplatform.agenda.constant.AgendaEventModificationType;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.model.AgendaUserSettings;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.RemoteProvider;
import org.exoplatform.agenda.notification.plugin.AgendaNotificationPlugin;
import org.exoplatform.agenda.notification.provider.MailTemplateProvider;
import org.exoplatform.agenda.plugin.RemoteProviderDefinitionPlugin;
import org.exoplatform.agenda.service.BaseAgendaEventTest;
import org.exoplatform.agenda.service.RecordingStatementInspector;
import org.exoplatform.agenda.service.RecordingStatementInspector.RecordedStatement;
import org.exoplatform.agenda.storage.AgendaEventStorage;
import org.exoplatform.agenda.storage.cached.CachedAgendaRemoteEventStorage;
import org.exoplatform.agenda.util.NotificationUtils;
import org.exoplatform.commons.api.notification.NotificationContext;
import org.exoplatform.commons.api.notification.model.ArgumentLiteral;
import org.exoplatform.commons.api.notification.model.MessageInfo;
import org.exoplatform.commons.api.notification.model.NotificationInfo;
import org.exoplatform.commons.api.notification.model.PluginKey;
import org.exoplatform.commons.api.notification.service.template.TemplateContext;
import org.exoplatform.commons.notification.impl.NotificationContextImpl;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.container.xml.ValueParam;
import org.exoplatform.services.cache.CacheService;
import org.exoplatform.social.core.identity.model.Identity;

/**
 * The reads a notification of an event costs: the providers' list is read once
 * for all recipients and every write of it is seen by the next read, and the
 * cancellation of a deleted event reads neither the event nor its tokens, with
 * the same subject, template parameters and calendar file. A recipient with no
 * time zone gets the calendar file in UTC.
 */
public class AgendaNotificationReadsTest extends BaseAgendaEventTest {

  private static final ArgumentLiteral<String> EVENT_TITLE   = new ArgumentLiteral<>(String.class, "eventTitle");

  private static final Pattern                 EVENT_READ    = Pattern.compile("from\\s+exo_agenda_event\\s");

  private static final Pattern                 PROVIDER_READ = Pattern.compile("from\\s+exo_agenda_remote_provider\\s");

  @After
  public void stopRecording() {
    RecordingStatementInspector.stop();
  }

  @Test
  public void testSecondRenderingReadsNoRemoteProvider() throws Exception {
    NotificationInfo notification = notificationOf(createSpaceEvent(),
                                                   NotificationUtils.AGENDA_EVENT_ADDED_NOTIFICATION_PLUGIN,
                                                   AgendaEventModificationType.ADDED);
    notification.setTo("testuser2");
    container.getComponentInstanceOfType(CacheService.class)
             .getCacheInstance(CachedAgendaRemoteEventStorage.REMOTE_PROVIDERS_CACHE_NAME)
             .clearCache();

    RecordingStatementInspector.start();
    assertNotNull(renderMail(notification, NotificationUtils.EVENT_ADDED_KEY));
    List<RecordedStatement> first = RecordingStatementInspector.stop();
    RecordingStatementInspector.start();
    assertNotNull(renderMail(notification, NotificationUtils.EVENT_ADDED_KEY));
    List<RecordedStatement> second = RecordingStatementInspector.stop();

    assertEquals("the control: the list is read once, when it isn't cached", 1, countReads(first, PROVIDER_READ));
    assertEquals(0, countReads(second, PROVIDER_READ));
  }

  @Test
  public void testEveryProviderWriteIsSeenByTheNextRead() throws Exception {
    String name = "agenda.cachedProvider" + RandomUtils.nextInt();
    agendaRemoteEventService.getRemoteProviders();

    // An OAuth connector registered without an API key is saved disabled
    agendaRemoteEventService.saveRemoteProviderPlugin(providerPlugin(name, null));
    assertFalse(readProvider(name).isEnabled());

    agendaRemoteEventService.saveRemoteProviderApiKey(name, "api key");
    assertEquals("api key", readProvider(name).getApiKey());

    agendaRemoteEventService.saveRemoteProviderSecretKey(name, "secret key");
    assertEquals("secret key", readProvider(name).getSecretKey());

    agendaRemoteEventService.saveRemoteProviderStatus(name, true, true);
    assertTrue(readProvider(name).isEnabled());

    RemoteProvider provider = readProvider(name);
    provider.setApiKey("saved api key");
    agendaRemoteEventService.saveRemoteProvider(provider);
    assertEquals("saved api key", readProvider(name).getApiKey());

    // The registration of a connector already stored without a key gives it one
    String keyless = name + "-keyless";
    agendaRemoteEventService.saveRemoteProviderPlugin(providerPlugin(keyless, null));
    assertTrue(readProvider(keyless).getApiKey() == null || readProvider(keyless).getApiKey().isEmpty());
    agendaRemoteEventService.saveRemoteProviderPlugin(providerPlugin(keyless, "key of the plugin"));
    assertEquals("key of the plugin", readProvider(keyless).getApiKey());
  }

  @Test
  public void testDeletedEventIsNotReadAndKeepsSubjectParametersAndCalendarFile() throws Exception {
    removeTimeZone(testuser5Identity);
    Event createdEvent = createSpaceEvent();
    NotificationInfo notification = notificationOf(createdEvent,
                                                   NotificationUtils.AGENDA_EVENT_MODIFIED_NOTIFICATION_PLUGIN,
                                                   AgendaEventModificationType.DELETED);
    notification.setTo("testuser5");
    // The attendees were read in this same request
    container.getComponentInstanceOfType(AgendaEventStorage.class).deleteEventAfterRead(createdEvent.getId());
    restartTransaction();

    RecordingStatementInspector.start();
    MessageInfo message = renderMail(notification, NotificationUtils.EVENT_MODIFIED_KEY);
    List<RecordedStatement> statements = RecordingStatementInspector.stop();
    TemplateContext parameters = parametersOf(notification);
    assertEquals(statements.toString(), 0, countReads(statements, EVENT_READ));

    // The control: a notification holding no status reads the event
    notification.with(NotificationUtils.STORED_PARAMETER_EVENT_STATUS, "");
    RecordingStatementInspector.start();
    MessageInfo readingMessage = renderMail(notification, NotificationUtils.EVENT_MODIFIED_KEY);
    List<RecordedStatement> readingStatements = RecordingStatementInspector.stop();
    TemplateContext readingParameters = parametersOf(notification);
    assertEquals("one read for the event and one for each of the three tokens",
                 4,
                 countReads(readingStatements, EVENT_READ));

    assertNotNull(message);
    assertNotNull(readingMessage);
    assertEquals(readingMessage.getSubject(), message.getSubject());
    // The attachment's stream is read once
    String calendarFile = calendarFileOf(message);
    assertEquals(calendarFileOf(readingMessage), calendarFile);
    assertEquals(withoutStatus(readingParameters), withoutStatus(parameters));
    assertTrue(String.valueOf(parameters.get("acceptedResponseURL")).endsWith("&token=&redirect=true"));
    assertTrue(calendarFile, calendarFile.contains("TZID:Etc/UTC"));
  }

  @Test
  public void testEventWithNoTimeZoneIsSentToARecipientWithNone() throws Exception {
    removeTimeZone(testuser5Identity);
    ZonedDateTime start = ZonedDateTime.now().withNano(0);
    Event event = newEventInstance(start, start, false);
    event.setTimeZoneId(null);
    Event createdEvent = createSpaceEvent(event);
    assertEquals("an event stored with no zone is read in this one",
                 ZoneOffset.UTC,
                 agendaEventService.getEventById(createdEvent.getId()).getTimeZoneId());
    NotificationInfo notification = notificationOf(createdEvent,
                                                   NotificationUtils.AGENDA_EVENT_ADDED_NOTIFICATION_PLUGIN,
                                                   AgendaEventModificationType.ADDED);
    notification.setTo("testuser5");

    MessageInfo message = renderMail(notification, NotificationUtils.EVENT_ADDED_KEY);

    assertNotNull(message);
    String calendarFile = calendarFileOf(message);
    assertTrue(calendarFile, calendarFile.contains("TZID:Etc/UTC"));
  }

  @Test
  public void testStoredCancelledDateIsReadAsAnyEvent() throws Exception {
    Event cancelledDate = createSpaceEvent().clone();
    cancelledDate.setStatus(EventStatus.CANCELLED);
    NotificationInfo notification = notificationOf(cancelledDate,
                                                   NotificationUtils.AGENDA_EVENT_MODIFIED_NOTIFICATION_PLUGIN,
                                                   AgendaEventModificationType.DELETED);
    notification.setTo("testuser5");

    MessageInfo message = renderMail(notification, NotificationUtils.EVENT_MODIFIED_KEY);
    String acceptURL = String.valueOf(parametersOf(notification).get("acceptedResponseURL"));

    assertNotNull(message);
    assertTrue("the availability is read on the event", calendarFileOf(message).contains("TRANSP:TRANSPARENT"));
    assertTrue(acceptURL, acceptURL.contains("&token="));
    assertFalse("its row is there, so it still gets a token", acceptURL.endsWith("&token=&redirect=true"));
  }

  private Event createSpaceEvent() throws Exception {
    ZonedDateTime start = ZonedDateTime.now().withNano(0);
    return createSpaceEvent(newEventInstance(start, start, false));
  }

  private Event createSpaceEvent(Event event) throws Exception {
    return createEvent(event.clone(),
                       Long.parseLong(testuser1Identity.getId()),
                       testuser1Identity,
                       testuser2Identity,
                       testuser5Identity);
  }

  /**
   * The notification the plugin raises for an event. The test container
   * registers no configuration for the cancellation plugin: the modification
   * one renders a cancellation with the same builder.
   */
  private NotificationInfo notificationOf(Event event,
                                          String pluginId,
                                          AgendaEventModificationType modificationType) throws Exception {
    InitParams initParams = new InitParams();
    ValueParam pluginKey = new ValueParam();
    pluginKey.setName("agenda.notification.plugin.key");
    pluginKey.setValue(pluginId);
    initParams.addParam(pluginKey);
    AgendaNotificationPlugin plugin = new AgendaNotificationPlugin(initParams,
                                                                  identityManager,
                                                                  agendaCalendarService,
                                                                  spaceService);
    NotificationContext ctx = NotificationContextImpl.cloneInstance()
                                                     .append(NotificationUtils.EVENT_AGENDA, event)
                                                     .append(NotificationUtils.EVENT_ATTENDEE,
                                                             agendaEventAttendeeService.getEventAttendees(event.getId())
                                                                                       .getEventAttendees())
                                                     .append(EVENT_TITLE, event.getSummary())
                                                     .append(NotificationUtils.EVENT_MODIFICATION_TYPE,
                                                             modificationType.name());
    return plugin.makeNotification(ctx);
  }

  private MessageInfo renderMail(NotificationInfo notification, PluginKey key) {
    NotificationContext ctx = NotificationContextImpl.cloneInstance().setNotificationInfo(notification);
    AgendaTemplateBuilder builder = new AgendaTemplateBuilder(new MailTemplateProvider(container, mailChannel()),
                                                              container,
                                                              key,
                                                              false,
                                                              false);
    MessageInfo messageInfo = builder.makeMessage(ctx);
    if (messageInfo == null && ctx.getException() != null) {
      throw new IllegalStateException("The notification could not be built", ctx.getException());
    }
    return messageInfo;
  }

  private TemplateContext parametersOf(NotificationInfo notification) {
    return NotificationUtils.buildTemplateParameters(notification.getTo(),
                                                     spaceService,
                                                     agendaEventAttendeeService,
                                                     new MailTemplateProvider(container, mailChannel()),
                                                     notification,
                                                     ZoneOffset.UTC);
  }

  private Map<String, Object> withoutStatus(TemplateContext parameters) {
    Map<String, Object> values = new HashMap<>(parameters);
    values.remove("eventStatus");
    return values;
  }

  private InitParams mailChannel() {
    InitParams initParams = new InitParams();
    ValueParam channelId = new ValueParam();
    channelId.setName("channel-id");
    channelId.setValue("MAIL_CHANNEL");
    initParams.addParam(channelId);
    return initParams;
  }

  /** The attached calendar file, without the lines carrying the time it was written. */
  private String calendarFileOf(MessageInfo messageInfo) throws IOException {
    assertNotNull(messageInfo.getAttachment());
    String text = new String(messageInfo.getAttachment().get(0).getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    return Arrays.stream(text.split("\\R"))
                 .filter(line -> !line.startsWith("DTSTAMP"))
                 .collect(Collectors.joining("\n"));
  }

  private long countReads(List<RecordedStatement> statements, Pattern table) {
    return statements.stream().filter(statement -> table.matcher(statement.sql().toLowerCase(Locale.ROOT)).find()).count();
  }

  private RemoteProvider readProvider(String name) {
    return agendaRemoteEventService.getRemoteProviders()
                                   .stream()
                                   .filter(provider -> name.equals(provider.getName()))
                                   .findFirst()
                                   .orElseThrow(() -> new AssertionError("No remote provider named " + name));
  }

  private RemoteProviderDefinitionPlugin providerPlugin(String name, String apiKey) {
    InitParams initParams = new InitParams();
    addParam(initParams, "connectorName", name);
    if (apiKey != null) {
      addParam(initParams, "connectorAPIKey", apiKey);
    }
    return new RemoteProviderDefinitionPlugin(initParams);
  }

  private void addParam(InitParams initParams, String name, String value) {
    ValueParam param = new ValueParam();
    param.setName(name);
    param.setValue(value);
    initParams.addParameter(param);
  }

  private void removeTimeZone(Identity identity) {
    long identityId = Long.parseLong(identity.getId());
    AgendaUserSettings settings = agendaUserSettingsService.getAgendaUserSettings(identityId);
    settings.setTimeZoneId(null);
    agendaUserSettingsService.saveAgendaUserSettings(identityId, settings);
  }

}
