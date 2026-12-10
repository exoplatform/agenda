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
package org.exoplatform.agenda.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.Test;

import org.exoplatform.agenda.constant.AgendaEventModificationType;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.notification.plugin.AgendaNotificationPlugin;
import org.exoplatform.agenda.notification.provider.MailTemplateProvider;
import org.exoplatform.agenda.service.BaseAgendaEventTest;
import org.exoplatform.commons.api.notification.NotificationContext;
import org.exoplatform.commons.api.notification.channel.template.TemplateProvider;
import org.exoplatform.commons.api.notification.model.ArgumentLiteral;
import org.exoplatform.commons.api.notification.model.NotificationInfo;
import org.exoplatform.commons.api.notification.plugin.NotificationPluginUtils;
import org.exoplatform.commons.api.notification.service.template.TemplateContext;
import org.exoplatform.commons.notification.impl.NotificationContextImpl;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.container.xml.ValueParam;

/**
 * The content links of the rich text a notification mail renders show the title
 * of their target only for the user the template context names under
 * {@code RECIPIENT}, and a restricted label when it names none. Every context
 * the agenda notification builders render with is created in one place of
 * {@link NotificationUtils}, so each helper that builds one is asserted to name
 * the notification's receiver.
 */
public class NotificationUtilsRecipientTest extends BaseAgendaEventTest {

  /**
   * The key the content transformer of social reads the recipient from. It is
   * spelled out here on purpose: the test pins the contract between the two
   * modules, not this module's own constant.
   */
  private static final String                  RECIPIENT_KEY = "RECIPIENT";

  private static final String                  RECIPIENT     = "testuser2";

  private static final ArgumentLiteral<String> EVENT_TITLE   = new ArgumentLiteral<>(String.class, "eventTitle");

  /**
   * The context of the mail of an event (invitation, modification,
   * cancellation), which renders the event's description, names its receiver.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testEventContextNamesTheRecipient() throws Exception {
    NotificationInfo notification = createdEventNotification();

    TemplateContext templateContext = NotificationUtils.buildTemplateParameters(RECIPIENT,
                                                                               spaceService,
                                                                               agendaEventAttendeeService,
                                                                               templateProvider(),
                                                                               notification,
                                                                               ZoneOffset.UTC);

    assertRecipientNamed("event", templateContext, notification);
  }

  /**
   * The context of the mail of an answer to an invitation, which renders the
   * event's description, names its receiver.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testReplyContextNamesTheRecipient() throws Exception {
    NotificationInfo notification = createdEventNotification();

    TemplateContext templateContext = NotificationUtils.buildTemplateReplyParameters(templateProvider(),
                                                                                    notification,
                                                                                    ZoneOffset.UTC,
                                                                                    false);

    assertRecipientNamed("reply", templateContext, notification);
  }

  /**
   * The other agenda notification contexts come from the same place, so a
   * builder that gains rich text later already names its receiver.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testEveryOtherContextNamesTheRecipient() throws Exception {
    NotificationInfo notification = createdEventNotification();
    TemplateProvider templateProvider = templateProvider();
    Map<String, Supplier<TemplateContext>> builders = new LinkedHashMap<>();
    builders.put("reminder",
                 () -> NotificationUtils.buildTemplateReminderParameters(spaceService,
                                                                         templateProvider,
                                                                         notification,
                                                                         ZoneOffset.UTC));
    builders.put("participation confirmed",
                 () -> NotificationUtils.buildTemplateParticipationConfirmedParameters(templateProvider,
                                                                                       notification,
                                                                                       ZoneOffset.UTC));
    builders.put("capacity reached", () -> NotificationUtils.buildTemplateCapacityReachedParameters(templateProvider, notification));
    builders.put("date poll", () -> NotificationUtils.buildTemplateDatePollParameters(spaceService, templateProvider, notification));
    builders.put("calendar shared", () -> NotificationUtils.buildTemplateCalendarSharedParameters(templateProvider, notification));
    builders.put("calendar edited", () -> NotificationUtils.buildTemplateCalendarEditedParameters(templateProvider, notification));

    builders.forEach((name, builder) -> assertRecipientNamed(name, builder.get(), notification));
  }

  /**
   * Checks the context names the notification's receiver, never the user who
   * made the change, and still carries the plugin and the receiver's language.
   */
  private void assertRecipientNamed(String name, TemplateContext templateContext, NotificationInfo notification) {
    assertNotNull(name, templateContext);
    assertEquals("The " + name + " template context must name the receiver of the notification",
                 notification.getTo(),
                 templateContext.get(RECIPIENT_KEY));
    assertEquals(RECIPIENT, templateContext.get(RECIPIENT_KEY));
    assertEquals(notification.getKey().getId(), templateContext.getPluginId());
    assertNotNull(templateContext.getLanguage());
    assertEquals(NotificationPluginUtils.getLanguage(RECIPIENT), templateContext.getLanguage());
  }

  private TemplateProvider templateProvider() {
    InitParams initParams = new InitParams();
    ValueParam channelId = new ValueParam();
    channelId.setName(TemplateProvider.CHANNEL_ID_KEY);
    channelId.setValue("MAIL_CHANNEL");
    initParams.addParam(channelId);
    return new MailTemplateProvider(container, initParams);
  }

  /**
   * The notification the platform raises when an event is created, built by the
   * real plugin over a real event so that every stored parameter the helpers
   * read is present, addressed to a user other than the one who made the event.
   */
  private NotificationInfo createdEventNotification() throws Exception {
    ZonedDateTime start = ZonedDateTime.now().withNano(0);
    Event event = newEventInstance(start, start, false);
    Event createdEvent = createEvent(event.clone(),
                                     Long.parseLong(testuser1Identity.getId()),
                                     testuser1Identity,
                                     testuser2Identity);

    InitParams initParams = new InitParams();
    ValueParam pluginKey = new ValueParam();
    pluginKey.setName("agenda.notification.plugin.key");
    pluginKey.setValue(NotificationUtils.AGENDA_EVENT_ADDED_NOTIFICATION_PLUGIN);
    initParams.addParam(pluginKey);

    AgendaNotificationPlugin plugin = new AgendaNotificationPlugin(initParams,
                                                                  identityManager,
                                                                  agendaCalendarService,
                                                                  spaceService);
    NotificationContext ctx = NotificationContextImpl.cloneInstance()
                                                     .append(NotificationUtils.EVENT_AGENDA, createdEvent)
                                                     .append(NotificationUtils.EVENT_ATTENDEE,
                                                             agendaEventAttendeeService.getEventAttendees(createdEvent.getId())
                                                                                       .getEventAttendees())
                                                     .append(EVENT_TITLE, createdEvent.getSummary())
                                                     .append(NotificationUtils.EVENT_MODIFICATION_TYPE,
                                                             AgendaEventModificationType.ADDED.name());
    NotificationInfo notification = plugin.makeNotification(ctx);
    assertNotNull(notification);
    notification.setFrom(testuser1Identity.getRemoteId());
    notification.setTo(RECIPIENT);
    return notification;
  }

}
