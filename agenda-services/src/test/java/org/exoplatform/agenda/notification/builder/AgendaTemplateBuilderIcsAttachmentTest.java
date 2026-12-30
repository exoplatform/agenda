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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;

import org.apache.commons.lang3.StringUtils;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;

import org.exoplatform.agenda.constant.AgendaEventModificationType;
import org.exoplatform.agenda.model.AgendaConnectorAccount;
import org.exoplatform.agenda.model.AgendaUserSettings;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.notification.plugin.AgendaNotificationPlugin;
import org.exoplatform.agenda.notification.provider.MailTemplateProvider;
import org.exoplatform.agenda.notification.provider.MobilePushTemplateProvider;
import org.exoplatform.agenda.notification.provider.WebTemplateProvider;
import org.exoplatform.agenda.plugin.RemoteEventCopyPlugin;
import org.exoplatform.agenda.service.AgendaRemoteCopyService;
import org.exoplatform.agenda.service.BaseAgendaEventTest;
import org.exoplatform.agenda.util.NotificationUtils;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.commons.api.notification.NotificationContext;
import org.exoplatform.commons.api.notification.model.ArgumentLiteral;
import org.exoplatform.commons.api.notification.model.MessageInfo;
import org.exoplatform.commons.api.notification.model.NotificationInfo;
import org.exoplatform.commons.api.notification.model.PluginKey;
import org.exoplatform.commons.api.notification.channel.template.TemplateProvider;
import org.exoplatform.commons.api.notification.service.template.TemplateContext;
import org.exoplatform.commons.notification.impl.NotificationContextImpl;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.container.xml.ValueParam;

import net.fortuna.ical4j.data.CalendarBuilder;
import net.fortuna.ical4j.model.Calendar;
import net.fortuna.ical4j.model.Component;
import net.fortuna.ical4j.model.component.VEvent;

/**
 * The truth table of the ICS suppression is pinned on its own predicate by
 * {@code IcsAttachmentSuppressionTest}. This one pins the <b>wiring</b>: that
 * the message the mail channel actually builds carries — or does not carry —
 * the {@code event.ics} part accordingly.
 *
 * <p>
 * It exists because the predicate being right proves nothing about the mail if
 * nothing calls it. It runs the real builder, over a real event created in the
 * container, against the recipient's real persisted settings.
 */
public class AgendaTemplateBuilderIcsAttachmentTest extends BaseAgendaEventTest {

  private static final ArgumentLiteral<String> EVENT_TITLE = new ArgumentLiteral<>(String.class, "eventTitle");

  private static final String                  CALDAV        = "agenda.caldavCalendar";

  private static final String                  GUEST_ADDRESS = "guest@example.com";

  /**
   * A recipient connected to CalDAV with meeting copies on receives the mail
   * without the file: their copy is coming, and the file would duplicate it.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testNoIcsForAConnectedUserWithCopiesEnabled() throws Exception {
    connectCaldav(testuser2Identity.getId(), true, true);

    MessageInfo messageInfo = buildMailFor("testuser2");

    Assert.assertNotNull("the message must still be built, only its attachment goes", messageInfo);
    Assert.assertNull("a user who will hold a synced copy must receive no event.ics",
                      messageInfo.getAttachment());
  }

  /**
   * The same recipient with copies switched off keeps the file: nothing will
   * be pushed to them, so the file is the only calendar object they get.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testIcsKeptWhenCopiesAreDisabled() throws Exception {
    connectCaldav(testuser2Identity.getId(), true, false);

    MessageInfo messageInfo = buildMailFor("testuser2");

    Assert.assertNotNull(messageInfo);
    assertHasIcs(messageInfo);
  }

  /**
   * A recipient with no connected account keeps the file — the common case,
   * and the one that must not regress.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testIcsKeptWhenNotConnected() throws Exception {
    MessageInfo messageInfo = buildMailFor("testuser3");

    Assert.assertNotNull(messageInfo);
    assertHasIcs(messageInfo);
  }

  /**
   * A guest keeps the file under any condition. A guest is not an organization
   * identity, so the builder resolves no identity id for it and reads the
   * default settings; the file must survive both of those.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testIcsAlwaysKeptForAGuest() throws Exception {
    // The invariant the guest clause rests on: a guest's address is not an
    // organization identity, so the builder resolves no id for it. If this
    // ever stopped holding, the clause below would be resting on nothing.
    Assert.assertEquals("a guest must not resolve to an organization identity",
                        0,
                        Utils.getIdentityIdByUsername(identityManager, GUEST_ADDRESS));

    MessageInfo messageInfo = buildMailFor(GUEST_ADDRESS);

    Assert.assertNotNull(messageInfo);
    assertHasIcs(messageInfo);
  }

  /**
   * <b>The Finding-2 wiring, end to end.</b> The recipient's settings predict a
   * copy — connected to CalDAV, copies on, the global switch on — and the
   * add-on that would write it says it is writing none. The mail must carry the
   * file: it is the recipient's only remaining way of getting the meeting.
   *
   * <p>
   * This is the case the first attempt at EXO-90247 shipped and the rig
   * measured as total silence, and it is pinned here rather than only on the
   * service because the service being right proves nothing about the mail if
   * the builder still reads the old prediction. It runs the real builder, over
   * a real event, against real persisted settings, with the add-on's answer
   * standing in the container the builder resolves from.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testIcsKeptWhenTheAddonDeclinesTheCopyTheSettingsPredict() throws Exception {
    connectCaldav(testuser2Identity.getId(), true, true);

    MessageInfo messageInfo = withRemoteCopyAddon(false, () -> buildMailFor("testuser2"));

    Assert.assertNotNull(messageInfo);
    assertHasIcs(messageInfo);
  }

  /**
   * The other direction of the same wiring: the settings predict no copy — the
   * global switch is off — and the add-on says it is writing one anyway, which
   * is what its server-side seeding pass really does. The file goes, because
   * attaching it there is what put the meeting twice in the recipient's
   * calendar.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testNoIcsWhenTheAddonWritesACopyTheSettingsDoNotPredict() throws Exception {
    connectCaldav(testuser2Identity.getId(), false, true);

    MessageInfo messageInfo = withRemoteCopyAddon(true, () -> buildMailFor("testuser2"));

    Assert.assertNotNull("the message must still be built, only its attachment goes", messageInfo);
    Assert.assertNull("a copy the add-on says it writes makes the file redundant", messageInfo.getAttachment());
  }

  /**
   * Runs a block with one add-on registered to answer for the copies it writes,
   * and takes it back out afterwards.
   *
   * <p>
   * The service is registered in the container the builder resolves its
   * collaborators from, which is the whole point: it pins that the builder goes
   * through it rather than reading the settings itself.
   *
   * @param writesCopy what the add-on answers for every recipient
   * @param block what to run while it is registered
   * @return whatever the block returned
   * @throws Exception whatever the block threw
   */
  private MessageInfo withRemoteCopyAddon(boolean writesCopy, MessageBuilder block) throws Exception {
    RemoteEventCopyPlugin plugin = (event, recipientIdentityId) -> writesCopy;
    ApplicationContext applicationContext = Mockito.mock(ApplicationContext.class);
    Mockito.when(applicationContext.getBeansOfType(RemoteEventCopyPlugin.class))
           .thenReturn(Collections.singletonMap("addon", plugin));
    container.registerComponentInstance(AgendaRemoteCopyService.class, new AgendaRemoteCopyService(applicationContext));
    try {
      return block.build();
    } finally {
      container.unregisterComponent(AgendaRemoteCopyService.class);
    }
  }

  /** What {@link #withRemoteCopyAddon(boolean, MessageBuilder)} runs. */
  @FunctionalInterface
  private interface MessageBuilder {
    /**
     * Builds the message under test.
     *
     * @return the message the mail channel would send
     * @throws Exception when it cannot be built
     */
    MessageInfo build() throws Exception;
  }

  /**
   * Only the attachment goes. The Accept / Decline / Tentative links are built
   * elsewhere — {@code NotificationUtils.buildTemplateParameters}, called
   * before the attachment block and untouched by it — and a recipient who
   * loses the file must still be able to answer from the mail.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testRsvpLinksSurviveTheSuppression() throws Exception {
    connectCaldav(testuser2Identity.getId(), true, true);

    NotificationInfo notification = createdEventNotification();
    notification.setTo("testuser2");
    TemplateContext templateContext = NotificationUtils.buildTemplateParameters("testuser2",
                                                                               spaceService,
                                                                               agendaEventAttendeeService,
                                                                               new MailTemplateProvider(container,
                                                                                                        channelInitParams("MAIL_CHANNEL")),
                                                                               notification,
                                                                               ZoneOffset.UTC);

    assertResponseLink(templateContext, "acceptedResponseURL");
    assertResponseLink(templateContext, "declinedResponseURL");
    assertResponseLink(templateContext, "tentativeResponseURL");
  }

  /**
   * Asserts one RSVP link is present in the rendered parameters as a real URL.
   *
   * @param templateContext parameters the mail template is rendered with
   * @param variableName name of the template variable holding the link
   */
  private void assertResponseLink(TemplateContext templateContext, String variableName) {
    Object url = templateContext.get(variableName);
    Assert.assertTrue(variableName + " must be a non-blank URL, was: " + url,
                      url instanceof String link && StringUtils.startsWith(link, "http"));
  }

  /**
   * Builds the mail message the agenda would send to one recipient for a newly
   * created space event.
   *
   * @param recipient username the mail is built for, or a guest's address
   * @return the message the mail channel would send
   * @throws Exception when the event or the notification cannot be built
   */
  private MessageInfo buildMailFor(String recipient) throws Exception {
    return buildMessage(createdEventNotification(),
                        recipient,
                        new MailTemplateProvider(container, channelInitParams("MAIL_CHANNEL")),
                        NotificationUtils.EVENT_ADDED_KEY,
                        false,
                        false);
  }

  /**
   * Builds the message one channel would send to one recipient.
   *
   * @param notification the notification to render
   * @param recipient username the message is built for, or a guest's address
   * @param templateProvider templates of the channel
   * @param key plugin of the notification
   * @param push whether the channel is the mobile push one
   * @param web whether the channel is the in-platform one
   * @return the message the channel would send
   */
  private MessageInfo buildMessage(NotificationInfo notification,
                                   String recipient,
                                   TemplateProvider templateProvider,
                                   PluginKey key,
                                   boolean push,
                                   boolean web) {
    notification.setTo(recipient);

    NotificationContext ctx = NotificationContextImpl.cloneInstance().setNotificationInfo(notification);
    AgendaTemplateBuilder builder = new AgendaTemplateBuilder(templateProvider, container, key, push, web);
    MessageInfo messageInfo = builder.makeMessage(ctx);
    // The builder swallows every failure and answers null. Left as it is, a
    // rendering failure would read as "no attachment" and pass the very
    // assertion these tests exist to make: re-thrown here so the suite says
    // what actually went wrong.
    if (messageInfo == null && ctx.getException() != null) {
      throw new IllegalStateException("The notification could not be built", ctx.getException());
    }
    return messageInfo;
  }

  /**
   * The notification the platform raises when a space event is created, built
   * by the real plugin over a real event so that every stored parameter the
   * builder reads is present.
   *
   * @return the notification, addressed to nobody in particular yet
   * @throws Exception when the event cannot be created
   */
  private NotificationInfo createdEventNotification() throws Exception {
    return notificationOf(createSpaceEvent(null),
                          NotificationUtils.AGENDA_EVENT_ADDED_NOTIFICATION_PLUGIN,
                          AgendaEventModificationType.ADDED);
  }

  /**
   * Creates a single space event.
   *
   * @param timeZone zone the event is stored in, null to keep the fixture's
   * @return the stored event
   * @throws Exception when it cannot be created
   */
  private Event createSpaceEvent(ZoneId timeZone) throws Exception {
    ZonedDateTime start = ZonedDateTime.now().withNano(0);
    Event event = newEventInstance(start, start, false);
    if (timeZone != null) {
      event.setTimeZoneId(timeZone);
      event.setRecurrence(null);
    }
    return createEvent(event.clone(),
                       Long.parseLong(testuser1Identity.getId()),
                       testuser1Identity,
                       testuser2Identity,
                       testuser3Identity,
                       spaceIdentity);
  }

  /**
   * The notification the platform raises about an event, built by the real
   * plugin.
   *
   * @param event the event, stored or just deleted
   * @param pluginId registered id of the notification plugin
   * @param modificationType what happened to the event
   * @return the notification, addressed to nobody in particular yet
   */
  private NotificationInfo notificationOf(Event event, String pluginId, AgendaEventModificationType modificationType) {
    return notificationOf(event,
                          agendaEventAttendeeService.getEventAttendees(event.getId()).getEventAttendees(),
                          pluginId,
                          modificationType);
  }

  /**
   * The same, with the attendees read before the event was deleted.
   *
   * @param createdEvent the event, stored or just deleted
   * @param attendees who the notification is about
   * @param pluginId registered id of the notification plugin
   * @param modificationType what happened to the event
   * @return the notification, addressed to nobody in particular yet
   */
  private NotificationInfo notificationOf(Event createdEvent,
                                          List<EventAttendee> attendees,
                                          String pluginId,
                                          AgendaEventModificationType modificationType) {
    // The registered plugin id, not an invented one: the mail rendering reads
    // the PluginConfig the test container registers under this very name, and
    // fails outright on anything else.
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
                                                     .append(NotificationUtils.EVENT_AGENDA, createdEvent)
                                                     .append(NotificationUtils.EVENT_ATTENDEE, attendees)
                                                     .append(EVENT_TITLE, createdEvent.getSummary())
                                                     .append(NotificationUtils.EVENT_MODIFICATION_TYPE,
                                                             modificationType.name());
    return plugin.makeNotification(ctx);
  }

  /**
   * The init params a notification template provider is registered with.
   *
   * @param channel id of the channel
   * @return init params naming the channel
   */
  private InitParams channelInitParams(String channel) {
    InitParams initParams = new InitParams();
    ValueParam channelId = new ValueParam();
    channelId.setName("channel-id");
    channelId.setValue(channel);
    initParams.addParam(channelId);
    return initParams;
  }

  /**
   * An internal recipient's mailed document says where the meeting lives: URL
   * names the event in eXo, and the description repeats it on a labelled line
   * because many clients never surface URL (EXO-89751).
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testMailedIcsCarriesTheEventLinkForAnInternalUser() throws Exception {
    String ics = icsOf(buildMailFor("testuser3"));

    String url = icsProperty(ics, "URL");
    Assert.assertNotNull("the mailed document must say where the event lives", url);
    Assert.assertTrue("URL must name the event in eXo: " + url, url.contains("/agenda?eventId="));

    String description = icsProperty(ics, "DESCRIPTION");
    Assert.assertNotNull(description);
    Assert.assertTrue("the description must carry the link too: " + description,
                      description.contains("/agenda?eventId="));
  }

  /**
   * EXO-90327: the mailed document says what the organiser chose. The fixture
   * event is created FREE ({@code BaseAgendaEventTest.newEventInstance}), so
   * the file every invitee's client imports must carry
   * {@code TRANSP:TRANSPARENT} and leave their time open.
   *
   * <p>
   * This pins the wiring, not the writer: {@code Utils.generateIcsFile} is
   * pinned over all four availabilities in {@code AgendaEventServiceTest}, and
   * what can still be wrong here is the builder handing it the wrong thing —
   * or nothing. Before EXO-90327 this document carried no {@code TRANSP} at
   * all, which RFC 5545 §3.8.2.7 reads as {@code OPAQUE}: the organiser's
   * choice stopped at the mail.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testMailedIcsCarriesTheEventAvailability() throws Exception {
    MessageInfo messageInfo = buildMailFor("testuser3");
    assertHasIcs(messageInfo);

    Assert.assertEquals("a free event must not book the invitee's time",
                        "TRANSP:TRANSPARENT",
                        icsProperty(icsOf(messageInfo), "TRANSP"));
  }

  /**
   * A guest has no eXo account, so the link would put them on a login screen.
   * The mail is the one channel that knows who it is going to, and it leaves
   * the link out for a guest — from URL and from the description alike.
   *
   * <p>
   * The guest still gets the file itself, and everything else in it: this is
   * about one link, not about withholding the meeting.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testMailedIcsWithholdsTheEventLinkFromAGuest() throws Exception {
    MessageInfo messageInfo = buildMailFor(GUEST_ADDRESS);
    assertHasIcs(messageInfo);
    String ics = icsOf(messageInfo);

    Assert.assertNull("a guest's document must carry no URL: " + icsProperty(ics, "URL"), icsProperty(ics, "URL"));

    String description = icsProperty(ics, "DESCRIPTION");
    Assert.assertNotNull("the guest still gets a described meeting", description);
    Assert.assertFalse("and no link to a screen they cannot reach: " + description,
                       description.contains("/agenda?eventId="));
  }

  /**
   * A meeting the assistant creates is stored in {@code ZoneOffset.UTC}, whose
   * id, « Z », the calendar library does not know (EXO-98649). A recipient
   * whose own zone is unknown reads the meeting in the meeting's zone: they
   * must be told of it by mail like anyone else.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testMeetingStoredInUtcOffsetReachesARecipientWithNoTimeZone() throws Exception {
    Event event = createSpaceEvent(ZoneOffset.UTC);
    assertTimeZoneUnknown();

    for (String recipient : List.of("testuser3", GUEST_ADDRESS)) {
      assertStartsAt(event, buildMessage(addedNotification(event), recipient, mailProvider(), NotificationUtils.EVENT_ADDED_KEY, false, false));
    }
  }

  /**
   * The same meeting, told on the site.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testMeetingStoredInUtcOffsetIsToldOnTheSite() throws Exception {
    assertTimeZoneUnknown();
    Event event = createSpaceEvent(ZoneOffset.UTC);

    assertStartsAt(event,
                   buildMessage(addedNotification(event),
                                "testuser3",
                                new WebTemplateProvider(container, channelInitParams("WEB_CHANNEL")),
                                NotificationUtils.EVENT_ADDED_KEY,
                                false,
                                true));
  }

  /**
   * The same meeting, told on the phone.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testMeetingStoredInUtcOffsetIsToldOnThePhone() throws Exception {
    assertTimeZoneUnknown();
    Event event = createSpaceEvent(ZoneOffset.UTC);

    assertStartsAt(event,
                   buildMessage(addedNotification(event),
                                "testuser3",
                                new MobilePushTemplateProvider(container, channelInitParams("PUSH_CHANNEL")),
                                NotificationUtils.EVENT_ADDED_KEY,
                                true,
                                false));
  }

  /**
   * The same meeting, changed.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testChangeOfAMeetingStoredInUtcOffsetReachesAGuest() throws Exception {
    Event event = createSpaceEvent(ZoneOffset.UTC);
    NotificationInfo notification = notificationOf(event,
                                                   NotificationUtils.AGENDA_EVENT_MODIFIED_NOTIFICATION_PLUGIN,
                                                   AgendaEventModificationType.UPDATED);

    assertStartsAt(event, buildMessage(notification, GUEST_ADDRESS, mailProvider(), NotificationUtils.EVENT_MODIFIED_KEY, false, false));
  }

  /**
   * A cancelled meeting is gone when its notification is built, so its zone is
   * no longer known and the builder reads it in {@code ZoneOffset.UTC},
   * whatever zone it was stored in (EXO-98649).
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testCancellationReachesARecipientWithNoTimeZone() throws Exception {
    assertTimeZoneUnknown();
    Event event = createSpaceEvent(ZoneId.of("Europe/Paris"));
    List<EventAttendee> attendees = agendaEventAttendeeService.getEventAttendees(event.getId()).getEventAttendees();
    restartTransaction();
    // Through the storage: the attendees were read in this same request
    agendaEventStorage.deleteEventAfterRead(event.getId());
    Assert.assertNull("the meeting must be gone for this test to prove anything",
                      agendaEventService.getEventById(event.getId()));

    for (String recipient : List.of("testuser3", GUEST_ADDRESS)) {
      NotificationInfo notification = notificationOf(event,
                                                     attendees,
                                                     NotificationUtils.AGENDA_EVENT_CANCELLED_NOTIFICATION_PLUGIN,
                                                     AgendaEventModificationType.DELETED);
      MessageInfo messageInfo = buildMessage(notification, recipient, mailProvider(), NotificationUtils.EVENT_CANCELLED_KEY, false, false);
      Assert.assertNotNull("the recipient must be told of the cancellation", messageInfo);
      Assert.assertNull("the file would add the cancelled meeting to their calendar", messageInfo.getAttachment());
    }
  }

  /**
   * A recipient whose own zone is an offset, which the calendar library does
   * not know either, is told of a meeting stored in a named zone.
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testMeetingReachesARecipientWhoseTimeZoneIsAnOffset() throws Exception {
    long identityId = Long.parseLong(testuser3Identity.getId());
    AgendaUserSettings settings = agendaUserSettingsService.getAgendaUserSettings(identityId);
    String timeZoneBefore = settings.getTimeZoneId();
    settings.setTimeZoneId("+02:00");
    agendaUserSettingsService.saveAgendaUserSettings(identityId, settings);
    try {
      Event event = createSpaceEvent(ZoneId.of("Europe/Paris"));

      assertStartsAt(event, buildMessage(addedNotification(event), "testuser3", mailProvider(), NotificationUtils.EVENT_ADDED_KEY, false, false));
    } finally {
      settings.setTimeZoneId(timeZoneBefore);
      agendaUserSettingsService.saveAgendaUserSettings(identityId, settings);
    }
  }

  /**
   * The hours of the text come with the name of the zone they are written in:
   * the recipient's, or UTC for a cancelled meeting whose recipient has no
   * saved zone, and never the zone the meeting was stored in (EXO-98649).
   *
   * @throws Exception when the notification cannot be built
   */
  @Test
  public void testHoursAreNamedAfterTheZoneTheyAreWrittenIn() throws Exception {
    NotificationInfo parisMeeting = addedNotification(createSpaceEvent(ZoneId.of("Europe/Paris")));
    NotificationInfo assistantMeeting = addedNotification(createSpaceEvent(ZoneOffset.UTC));

    assertHours(parisMeeting, "2027-07-12T10:00:00+02:00", ZoneOffset.UTC, "08:00", zoneName("UTC", false) + ": Z");
    assertHours(assistantMeeting, "2027-07-12T08:00:00Z", ZoneId.of("Europe/Paris"), "10:00", zoneName("Europe/Paris", true) + ": Europe/Paris");
    assertHours(assistantMeeting, "2027-01-12T09:00:00Z", ZoneId.of("Europe/Paris"), "10:00", zoneName("Europe/Paris", false) + ": Europe/Paris");
  }

  /**
   * Asserts the start and the zone's name given to the mail about the meeting
   * and to the mail about an answer to it.
   *
   * @param notification notification about the meeting
   * @param storedStart start the notification holds
   * @param zone zone the mail is written in
   * @param hour expected hour
   * @param zoneName expected name beside it
   */
  private void assertHours(NotificationInfo notification, String storedStart, ZoneId zone, String hour, String zoneName) {
    notification.setTo("testuser3");
    notification.with(NotificationUtils.STORED_PARAMETER_EVENT_START_DATE, storedStart)
                .with(NotificationUtils.STORED_PARAMETER_EVENT_END_DATE, storedStart);
    TemplateContext meeting = NotificationUtils.buildTemplateParameters("testuser3",
                                                                        spaceService,
                                                                        agendaEventAttendeeService,
                                                                        mailProvider(),
                                                                        notification,
                                                                        zone);
    TemplateContext answer = NotificationUtils.buildTemplateReplyParameters(mailProvider(), notification, zone, true);

    for (TemplateContext context : List.of(meeting, answer)) {
      Assert.assertEquals(hour, context.get("startDate"));
      Assert.assertEquals(zoneName, context.get("timeZoneName"));
    }
  }

  /**
   * @param id a zone's id
   * @param summerTime whether its summer name is asked for
   * @return the zone's name, in the language of the machine as the mail has it
   */
  private String zoneName(String id, boolean summerTime) {
    return TimeZone.getTimeZone(id).getDisplayName(summerTime, TimeZone.LONG);
  }

  /**
   * Asserts testuser3 has no saved time zone, without which the tests of an
   * unknown zone would prove nothing.
   */
  private void assertTimeZoneUnknown() {
    Assert.assertNull("the recipient's zone must be unknown",
                      agendaUserSettingsService.getAgendaUserSettings(Long.parseLong(testuser3Identity.getId())).getTimeZoneId());
  }

  /**
   * @param event a stored event
   * @return the notification of its creation
   */
  private NotificationInfo addedNotification(Event event) {
    return notificationOf(event, NotificationUtils.AGENDA_EVENT_ADDED_NOTIFICATION_PLUGIN, AgendaEventModificationType.ADDED);
  }

  /**
   * @return the templates of the mail channel
   */
  private MailTemplateProvider mailProvider() {
    return new MailTemplateProvider(container, channelInitParams("MAIL_CHANNEL"));
  }

  /**
   * Asserts a message exists and that its file, read back by the calendar
   * library, starts at the event's moment.
   *
   * @param event the event the message is about
   * @param messageInfo message a channel would send
   * @throws Exception when the file cannot be read
   */
  private void assertStartsAt(Event event, MessageInfo messageInfo) throws Exception {
    Assert.assertNotNull("the recipient must be told of the meeting", messageInfo);
    assertHasIcs(messageInfo);
    Calendar calendar = new CalendarBuilder().build(messageInfo.getAttachment().get(0).getInputStream());
    VEvent vevent = (VEvent) calendar.getComponent(Component.VEVENT);
    Assert.assertEquals(event.getStart().toInstant(), vevent.getStartDate().getDate().toInstant());
  }

  /**
   * Reads the {@code event.ics} part of a message as text, already unfolded so
   * a property broken over several lines (RFC 5545 &sect;3.1) can be matched
   * whole.
   *
   * @param messageInfo message the mail channel would send
   * @return the unfolded document
   * @throws IOException when the attachment cannot be read
   */
  private String icsOf(MessageInfo messageInfo) throws IOException {
    assertHasIcs(messageInfo);
    String text = new String(messageInfo.getAttachment().get(0).getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    return text.replace("\r\n ", "").replace("\r\n\t", "").replace("\n ", "").replace("\n\t", "");
  }

  /**
   * Reads one property out of an unfolded iCalendar document.
   *
   * @param ics unfolded document
   * @param propertyName property name, without its parameters
   * @return the whole property line, or null when the document has none
   */
  private String icsProperty(String ics, String propertyName) {
    return Arrays.stream(ics.split("\\R"))
                 .filter(line -> line.equals(propertyName) || line.startsWith(propertyName + ":")
                     || line.startsWith(propertyName + ";"))
                 .findFirst()
                 .orElse(null);
  }

  /**
   * Persists a connected CalDAV account for a user, with the two switches the
   * copy actually depends on.
   *
   * @param userIdentityId identity id of the user, as a string
   * @param automaticPushEvents value of the global copy switch
   * @param pushEnabled whether that account receives copies
   */
  private void connectCaldav(String userIdentityId, boolean automaticPushEvents, boolean pushEnabled) {
    long identityId = Long.parseLong(userIdentityId);
    AgendaUserSettings settings = agendaUserSettingsService.getAgendaUserSettings(identityId);
    settings.setAutomaticPushEvents(automaticPushEvents);
    List<AgendaConnectorAccount> accounts = new ArrayList<>();
    accounts.add(new AgendaConnectorAccount(CALDAV, "user@example.com", pushEnabled));
    settings.setConnectedConnectors(accounts);
    agendaUserSettingsService.saveAgendaUserSettings(identityId, settings);
  }

  /**
   * Asserts the message carries exactly one {@code event.ics} calendar part.
   *
   * @param messageInfo message the mail channel would send
   */
  private void assertHasIcs(MessageInfo messageInfo) {
    Assert.assertNotNull("the event.ics attachment is missing", messageInfo.getAttachment());
    Assert.assertEquals(1, messageInfo.getAttachment().size());
    Assert.assertEquals("event.ics", messageInfo.getAttachment().get(0).getName());
  }

}
