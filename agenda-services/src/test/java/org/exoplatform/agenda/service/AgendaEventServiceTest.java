/*
 * Copyright (C) 2020 eXo Platform SAS.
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
package org.exoplatform.agenda.service;

import static org.exoplatform.agenda.util.NotificationUtils.*;
import static org.exoplatform.agenda.util.Utils.generateIcsFile;
import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;

import org.exoplatform.commons.api.notification.model.MessageInfo;
import org.exoplatform.commons.api.notification.model.NotificationInfo;
import org.exoplatform.container.component.RequestLifeCycle;
import org.exoplatform.services.mail.Attachment;
import org.junit.Test;

import org.exoplatform.agenda.constant.*;
import org.exoplatform.agenda.dao.EventRecurrenceDAO;
import org.exoplatform.agenda.entity.EventRecurrenceEntity;
import org.exoplatform.agenda.exception.AgendaException;
import org.exoplatform.agenda.exception.AgendaExceptionType;
import org.exoplatform.agenda.model.*;
import org.exoplatform.agenda.plugin.AgendaGuestUserIdentityProvider;
import org.exoplatform.agenda.storage.AgendaEventAttendeeStorage;
import org.exoplatform.agenda.util.AgendaDateUtils;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.identity.model.Profile;
import org.exoplatform.social.core.identity.provider.OrganizationIdentityProvider;
import org.exoplatform.social.core.identity.provider.SpaceIdentityProvider;

public class AgendaEventServiceTest extends BaseAgendaEventTest {

  /**
   * eXIP 7.3.0.20 Open Event, US01 (EXO-89477): the flag is carried end to end
   * by the full saves that rebuild the Event positionally, is kept when a save
   * does not state it, and is never true on a personal calendar. Reads go
   * through the cached storage, which returns a clone: a clone() that dropped
   * the field would fail the first assertion.
   */
  @Test
  public void testOpenEventFlagCarriedByFullSaves() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long userIdentityId = Long.parseLong(testuser1Identity.getId());

    // Created open in a space calendar
    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    event.setRecurrence(null);
    event.setOpen(true);
    Event createdEvent = createEvent(event.clone(), userIdentityId, testuser2Identity);
    long eventId = createdEvent.getId();
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(eventId).getOpen());
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(eventId, null, userIdentityId).getOpen());

    // A full save that does not state the flag (null) keeps it, and reports no
    // toggle: the audit follows what was written, not what the payload carried
    Event storedEvent = agendaEventService.getEventById(eventId, ZoneOffset.UTC, userIdentityId);
    Event updatedEvent = storedEvent.clone();
    updatedEvent.setOpen(null);
    eventUpdateReference.set(null);
    agendaEventService.updateEvent(updatedEvent,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   userIdentityId);
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(eventId).getOpen());
    assertNotNull(eventUpdateReference.get());
    assertFalse(eventUpdateReference.get().hasModification(AgendaEventModificationType.OPEN_UPDATED));

    // An explicit value is applied by the same save
    updatedEvent = agendaEventService.getEventById(eventId, ZoneOffset.UTC, userIdentityId).clone();
    updatedEvent.setOpen(false);
    agendaEventService.updateEvent(updatedEvent,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   userIdentityId);
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(eventId).getOpen());

    // An explicit true by an editor opens it through the same save
    updatedEvent = agendaEventService.getEventById(eventId, ZoneOffset.UTC, userIdentityId).clone();
    updatedEvent.setOpen(true);
    agendaEventService.updateEvent(updatedEvent,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   userIdentityId);
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(eventId).getOpen());

    // Moved to a personal calendar with the flag unspecified: the invariant is
    // evaluated on the target calendar, so the event is locked by the move —
    // and the audit reports that toggle, which the payload never asked for
    updatedEvent = agendaEventService.getEventById(eventId, ZoneOffset.UTC, userIdentityId).clone();
    updatedEvent.setCalendarId(calendar.getId());
    updatedEvent.setOpen(null);
    eventUpdateReference.set(null);
    agendaEventService.updateEvent(updatedEvent,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   userIdentityId);
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(eventId).getOpen());
    assertNotNull(eventUpdateReference.get());
    assertTrue(eventUpdateReference.get().hasModification(AgendaEventModificationType.OPEN_UPDATED));

    // Absent at creation means locked
    Event lockedEvent = newEventInstance(start, start, true);
    lockedEvent.setCalendarId(spaceCalendar.getId());
    lockedEvent.setRecurrence(null);
    lockedEvent.setOpen(null);
    Event createdLockedEvent = createEvent(lockedEvent.clone(), userIdentityId, testuser2Identity);
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(createdLockedEvent.getId()).getOpen());

    // Never open on a personal calendar, whatever the client sends
    Event personalEvent = newEventInstance(start, start, true);
    personalEvent.setRecurrence(null);
    personalEvent.setOpen(true);
    Event createdPersonalEvent = createEvent(personalEvent.clone(), userIdentityId, testuser2Identity);
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(createdPersonalEvent.getId()).getOpen());

    // ... nor through a full save that states it
    Event personalUpdate = agendaEventService.getEventById(createdPersonalEvent.getId(), ZoneOffset.UTC, userIdentityId).clone();
    personalUpdate.setOpen(true);
    agendaEventService.updateEvent(personalUpdate,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   userIdentityId);
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(createdPersonalEvent.getId()).getOpen());

    // Never open on a date poll either (open date polls are eXIP 7.3.0.40): the
    // status is derived by the server from the date options, not sent by the
    // client, so the invariant reads the derived status
    Event datePoll = newEventInstance(start, start, true);
    datePoll.setCalendarId(spaceCalendar.getId());
    datePoll.setRecurrence(null);
    datePoll.setOpen(true);
    List<EventDateOption> dateOptions = Arrays.asList(new EventDateOption(0, 0, start, start.plusHours(1), false, false, null),
                                                      new EventDateOption(0, 0, start.plusDays(1), start.plusDays(1).plusHours(1), false, false, null));
    Event createdDatePoll = agendaEventService.createEvent(datePoll.clone(),
                                                           Collections.emptyList(),
                                                           Collections.emptyList(),
                                                           Collections.emptyList(),
                                                           dateOptions,
                                                           null,
                                                           false,
                                                           userIdentityId);
    assertEquals(EventStatus.TENTATIVE, agendaEventService.getEventById(createdDatePoll.getId()).getStatus());
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(createdDatePoll.getId()).getOpen());
  }

  /**
   * eXIP 7.3.0.20 Open Event, US02 (EXO-89478): the padlock of the event page
   * patches the flag. The right is the event's existing edit right; an
   * invariant of US01 is refused when the patch asks to open, and applied
   * silently — locking the event, as the full-save path does — when the patch
   * merely moves an already-open event; the toggle resets no participant
   * answer.
   */
  @Test
  public void testOpenEventPatchedFromTheEventPage() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorIdentityId = Long.parseLong(testuser1Identity.getId());
    long attendeeIdentityId = Long.parseLong(testuser2Identity.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    event.setRecurrence(null);
    Event createdEvent = createEvent(event.clone(), creatorIdentityId, testuser2Identity);
    long eventId = createdEvent.getId();
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(eventId).getOpen());

    // An attendee answers before the toggle
    agendaEventAttendeeService.sendEventResponse(eventId, attendeeIdentityId, EventAttendeeResponse.ACCEPTED);
    assertEquals(EventAttendeeResponse.ACCEPTED,
                 agendaEventAttendeeService.getEventResponse(eventId, null, attendeeIdentityId));

    // A user without the edit right cannot toggle
    try {
      agendaEventService.updateEventFields(eventId, getFields("open", "true"), false, false, attendeeIdentityId);
      fail("An attendee without update right should not open the event");
    } catch (IllegalAccessException e) {
      // Expected
    }
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(eventId).getOpen());

    // The editor opens it, and no answer is reset by the toggle
    agendaEventService.updateEventFields(eventId, getFields("open", "true"), false, false, creatorIdentityId);
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(eventId).getOpen());
    assertEquals(EventAttendeeResponse.ACCEPTED,
                 agendaEventAttendeeService.getEventResponse(eventId, null, attendeeIdentityId));
    assertNotNull(eventUpdateReference.get());
    assertTrue(eventUpdateReference.get().hasModification(AgendaEventModificationType.OPEN_UPDATED));

    // ... and locks it again
    agendaEventService.updateEventFields(eventId, getFields("open", "false"), false, false, creatorIdentityId);
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(eventId).getOpen());
    assertEquals(EventAttendeeResponse.ACCEPTED,
                 agendaEventAttendeeService.getEventResponse(eventId, null, attendeeIdentityId));

    // A patch that does not touch the flag leaves it, and reports no toggle
    eventUpdateReference.set(null);
    agendaEventService.updateEventFields(eventId, getFields("summary", "patched"), false, false, creatorIdentityId);
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(eventId).getOpen());
    assertFalse(eventUpdateReference.get().hasModification(AgendaEventModificationType.OPEN_UPDATED));

    // Opening a personal-calendar event is refused, not silently ignored
    Event personalEvent = newEventInstance(start, start, true);
    personalEvent.setRecurrence(null);
    Event createdPersonalEvent = createEvent(personalEvent.clone(), creatorIdentityId, testuser2Identity);
    try {
      agendaEventService.updateEventFields(createdPersonalEvent.getId(),
                                           getFields("open", "true"),
                                           false,
                                           false,
                                           creatorIdentityId);
      fail("A personal calendar event should not be opened");
    } catch (IllegalArgumentException e) {
      assertEquals("agenda.openEvent.notAllowed", e.getMessage());
    }
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(createdPersonalEvent.getId()).getOpen());

    // Being allowed to update an event does not grant filing it into a calendar
    // one may not create in: the patch path enforces this like the full save,
    // and canUpdateEvent is satisfied by a mere attendee when the event allows
    // attendees to update it
    Event sharedEvent = newEventInstance(start, start, true);
    sharedEvent.setCalendarId(spaceCalendar.getId());
    sharedEvent.setRecurrence(null);
    sharedEvent.setAllowAttendeeToUpdate(true);
    Event createdSharedEvent = createEvent(sharedEvent.clone(), creatorIdentityId, testuser2Identity);
    assertTrue(agendaEventService.canUpdateEvent(agendaEventService.getEventById(createdSharedEvent.getId()),
                                                 attendeeIdentityId));
    try {
      agendaEventService.updateEventFields(createdSharedEvent.getId(),
                                           getFields("calendarId", String.valueOf(calendar.getId())),
                                           false,
                                           false,
                                           attendeeIdentityId);
      fail("An attendee should not move the event into a calendar they cannot create in");
    } catch (IllegalAccessException e) {
      // Expected
    }
    assertEquals(spaceCalendar.getId(), agendaEventService.getEventById(createdSharedEvent.getId()).getCalendarId());

    // An unsupported field is a caller error too (400), not a server error
    try {
      agendaEventService.updateEventFields(eventId, getFields("unknownField", "value"), false, false, creatorIdentityId);
      fail("An unsupported field should be refused");
    } catch (IllegalArgumentException e) {
      assertEquals("agenda.eventFieldNotSupported", e.getMessage());
    }

    // A patch that does not carry the flag never fails on it: an already-open
    // event stays patchable on any other field
    agendaEventService.updateEventFields(eventId, getFields("open", "true"), false, false, creatorIdentityId);
    agendaEventService.updateEventFields(eventId, getFields("location", "elsewhere"), false, false, creatorIdentityId);
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(eventId).getOpen());

    // ... and moving that open event to a personal calendar locks it silently,
    // as a full save of the same operation does — and the audit says so
    eventUpdateReference.set(null);
    agendaEventService.updateEventFields(eventId,
                                         getFields("calendarId", String.valueOf(calendar.getId())),
                                         false,
                                         false,
                                         creatorIdentityId);
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(eventId).getOpen());
    assertNotNull(eventUpdateReference.get());
    assertTrue(eventUpdateReference.get().hasModification(AgendaEventModificationType.OPEN_UPDATED));
  }

  /**
   * eXIP 7.3.0.20 Open Event, US02 (EXO-89478), then US06 (EXO-90517): a
   * series patched with {@code updateAllOccurrences = false} flips alone. That
   * boolean is load-bearing: with {@code true}, {@code updateEventFields}
   * merges the change into every exceptional occurrence of the series (the
   * padlock sends {@code true} since US06, and the flag is a property of each
   * row); with {@code false}, the stored rows are left as they are, flag
   * included. This pins the series-only path: the series flips and reports
   * the toggle once, the exceptional occurrence survives with its own row
   * still false (which is what the wire then carries for it,
   * {@code RestEntityBuilderOpenFlagTest}), and the page still resolves that
   * surviving row for the occurrence.
   * <p>
   * Mutation note: with the {@code updateAllOccurrences} guard removed, the
   * merge runs on the row, which carries nothing of its own, and the intent
   * rule drops it: the survival assertion (one row left) fails first.
   */
  @Test
  public void testOpenEventPatchedOnTheSeriesKeepsItsExceptionalOccurrences() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorIdentityId = Long.parseLong(testuser1Identity.getId());

    Event series = newEventInstance(start, start, true);
    series.setCalendarId(spaceCalendar.getId());
    Event createdSeries = createEvent(series.clone(), creatorIdentityId, testuser2Identity);
    long seriesId = createdSeries.getId();
    assertNotNull(createdSeries.getRecurrence());
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(seriesId).getOpen());

    Event exceptionalOccurrence = agendaEventService.saveEventExceptionalOccurrence(seriesId, start);
    assertNotNull(exceptionalOccurrence);
    assertEquals(1, agendaEventService.getExceptionalOccurrenceEvents(seriesId, ZoneOffset.UTC, creatorIdentityId).size());

    // A series-only patch; the padlock of the page sends true since US06
    eventUpdateReference.set(null);
    agendaEventService.updateEventFields(seriesId, getFields("open", "true"), false, false, creatorIdentityId);

    assertEquals(Boolean.TRUE, agendaEventService.getEventById(seriesId).getOpen());
    assertNotNull(eventUpdateReference.get());
    assertTrue(eventUpdateReference.get().hasModification(AgendaEventModificationType.OPEN_UPDATED));

    // The exceptional occurrence survives the toggle, and its own row stays
    // false: a series-only patch leaves the stored rows alone
    List<Event> exceptionalOccurrences = agendaEventService.getExceptionalOccurrenceEvents(seriesId,
                                                                                            ZoneOffset.UTC,
                                                                                            creatorIdentityId);
    assertEquals(1, exceptionalOccurrences.size());
    assertEquals(exceptionalOccurrence.getId(), exceptionalOccurrences.get(0).getId());
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(exceptionalOccurrence.getId()).getOpen());

    // The occurrence the page resolves is that surviving row, under the series
    Event pageOccurrence = agendaEventService.getEventOccurrence(seriesId, start, ZoneOffset.UTC, creatorIdentityId);
    assertNotNull(pageOccurrence);
    assertEquals(exceptionalOccurrence.getId(), pageOccurrence.getId());
    assertEquals(seriesId, pageOccurrence.getParentId());
  }

  /**
   * eXIP 7.3.0.20 Open Event, US06 (EXO-90517): one date of a series may carry
   * its own open state. A materialised date inherits the state of its series,
   * and from then on it is its own — a date opened alone does not open its
   * series, and a date left alone follows its series.
   * <p>
   * Until US06 the flag belonged to the series alone and this test asserted
   * that an occurrence row stayed false whatever was written on it. The
   * contract changed once a change on a series stopped deleting the dates
   * modified under it: before that, a value written on such a row died at the
   * next save of its series.
   */
  @Test
  public void testOpenEventFlagOfOccurrenceIsItsOwn() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long userIdentityId = Long.parseLong(testuser1Identity.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    event.setOpen(true);
    Event createdEvent = createEvent(event.clone(), userIdentityId, testuser2Identity);
    assertNotNull(createdEvent.getRecurrence());
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(createdEvent.getId()).getOpen());

    // A date materialised out of an open series inherits its state
    Event exceptionalOccurrence = agendaEventService.saveEventExceptionalOccurrence(createdEvent.getId(), start);
    assertNotNull(exceptionalOccurrence);
    assertTrue(exceptionalOccurrence.getParentId() > 0);
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(exceptionalOccurrence.getId()).getOpen());

    restartTransaction();

    // and can then be locked alone, without locking its series
    Event occurrenceUpdate = agendaEventService.getEventById(exceptionalOccurrence.getId(), ZoneOffset.UTC, userIdentityId)
                                               .clone();
    occurrenceUpdate.setOpen(false);
    agendaEventService.updateEvent(occurrenceUpdate,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   userIdentityId);
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(exceptionalOccurrence.getId()).getOpen());
    assertEquals("locking one date must not lock its series",
                 Boolean.TRUE,
                 agendaEventService.getEventById(createdEvent.getId()).getOpen());

    // The form's "this occurrence only" creates the date through createEvent,
    // and the state it carries is applied to that date alone
    ZonedDateTime otherOccurrenceId = start.plusDays(1);
    Event formOccurrence = newEventInstance(otherOccurrenceId, otherOccurrenceId, true);
    formOccurrence.setCalendarId(spaceCalendar.getId());
    formOccurrence.setRecurrence(null);
    formOccurrence.setParentId(createdEvent.getId());
    formOccurrence.setOccurrence(new EventOccurrence(otherOccurrenceId, true, false));
    formOccurrence.setOpen(false);
    Event createdOccurrence = createEvent(formOccurrence.clone(), userIdentityId, testuser2Identity);
    assertTrue(createdOccurrence.getParentId() > 0);
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(createdOccurrence.getId()).getOpen());
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(createdEvent.getId()).getOpen());
    // NOTE: RestEntityBuilder.fromEvent cannot be called from here: building the
    // calendar owner's identity entity goes through the social
    // EntityBuilder.updateCachedEtagValue, which dereferences
    // ApplicationContextImpl.getCurrent() (null outside a JAX-RS request:
    // NPE on ApplicationContext.getProperties(), observed 2026-09-17). The
    // resolution rule the wire applies is pinned on its own in
    // RestEntityBuilderOpenFlagTest.
  }

  /**
   * The state a date carries of its own survives a change on its series, while
   * a date that never had one follows it — the per-property rule of the PO
   * (2026-09-23) applied to the padlock.
   */
  @Test
  public void testOpenStateCustomisedOnOneDateSurvivesASeriesChange() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    event.setOpen(true);
    Event series = createEvent(event.clone(), creatorId, testuser1Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 2);
    Event lockedDate = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                        occurrences.get(0).getOccurrence().getId());
    Event followingDate = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                           occurrences.get(1).getOccurrence().getId());
    // A room of its own keeps that date as a row; everything else stays the series'
    Event followingDateUpdate = agendaEventService.getEventById(followingDate.getId(), ZoneOffset.UTC, creatorId).clone();
    followingDateUpdate.setLocation("room B");
    agendaEventService.updateEvent(followingDateUpdate,
                                   agendaEventAttendeeService.getEventAttendees(followingDate.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    restartTransaction();

    // One date is locked on its own, the other keeps the series' state
    Event lockedUpdate = agendaEventService.getEventById(lockedDate.getId(), ZoneOffset.UTC, creatorId).clone();
    lockedUpdate.setOpen(false);
    agendaEventService.updateEvent(lockedUpdate,
                                   agendaEventAttendeeService.getEventAttendees(lockedDate.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    // The organiser then corrects the summary of the whole series
    Event seriesToUpdate = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
    seriesToUpdate.setSummary("weekly sync");
    agendaEventService.updateEvent(seriesToUpdate,
                                   agendaEventAttendeeService.getEventAttendees(series.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);

    assertEquals("the date locked on purpose stays locked",
                 Boolean.FALSE,
                 agendaEventService.getEventById(lockedDate.getId()).getOpen());
    assertEquals("the date that carried no state of its own stays with its series",
                 Boolean.TRUE,
                 agendaEventService.getEventById(followingDate.getId()).getOpen());
    assertEquals("and both take the change made on the series",
                 "weekly sync",
                 agendaEventService.getEventById(lockedDate.getId()).getSummary());
    // Known blind spot of a rule derived by comparison rather than recorded:
    // once the organiser locks the whole series, a date locked on purpose holds
    // the same value as one that merely followed, so re-opening the series
    // re-opens both. Recording the overridden properties on the row is what
    // would tell them apart; it is a schema change and a decision of its own.
  }

  /**
   * visibility (EXO-90322) reached the model after this merge was written, and
   * a property the merge does not name is one a series change never reaches on
   * a customised date — where the rows used to be recreated from the series and
   * inherited it. It decides what a published calendar link shows, so a date
   * left more visible than its series would leak through the feed. Both entry
   * points are exercised: the full save and the patch on every occurrence.
   */
  @Test
  public void testVisibilityOfTheSeriesReachesTheDatesIndividuallyModified() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(event.clone(), creatorId, testuser1Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 2);
    Event customisedDate = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                            occurrences.get(0).getOccurrence().getId());
    Event followingDate = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                           occurrences.get(1).getOccurrence().getId());
    // A room of its own keeps that date as a row; its visibility stays the series'
    Event followingUpdate = agendaEventService.getEventById(followingDate.getId(), ZoneOffset.UTC, creatorId).clone();
    followingUpdate.setLocation("room B");
    agendaEventService.updateEvent(followingUpdate,
                                   agendaEventAttendeeService.getEventAttendees(followingDate.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    restartTransaction();

    // One date is made private on its own
    Event customisedUpdate = agendaEventService.getEventById(customisedDate.getId(), ZoneOffset.UTC, creatorId).clone();
    customisedUpdate.setVisibility(EventVisibility.PRIVATE);
    agendaEventService.updateEvent(customisedUpdate,
                                   agendaEventAttendeeService.getEventAttendees(customisedDate.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    restartTransaction();

    // The organiser then makes the whole series public
    Event seriesToUpdate = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
    seriesToUpdate.setVisibility(EventVisibility.PUBLIC);
    agendaEventService.updateEvent(seriesToUpdate,
                                   agendaEventAttendeeService.getEventAttendees(series.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);

    assertEquals("the date that carried no visibility of its own follows the series",
                 EventVisibility.PUBLIC,
                 agendaEventService.getEventById(followingDate.getId()).getVisibility());
    assertEquals("the date made private on purpose stays private",
                 EventVisibility.PRIVATE,
                 agendaEventService.getEventById(customisedDate.getId()).getVisibility());

    // The patch entry point is the second face of the same door
    agendaEventService.updateEventFields(series.getId(),
                                         getFields("visibility", EventVisibility.DEFAULT.name()),
                                         true,
                                         false,
                                         creatorId);
    assertEquals("a patch applied to every occurrence reaches the date that followed",
                 EventVisibility.DEFAULT,
                 agendaEventService.getEventById(followingDate.getId()).getVisibility());
    assertEquals("and still leaves the customised date alone",
                 EventVisibility.PRIVATE,
                 agendaEventService.getEventById(customisedDate.getId()).getVisibility());

    // The direction the harm names: the series made LESS visible, and the date
    // that followed it must not be left more visible than its series
    Event seriesToMask = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
    seriesToMask.setVisibility(EventVisibility.PRIVATE);
    agendaEventService.updateEvent(seriesToMask,
                                   agendaEventAttendeeService.getEventAttendees(series.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    assertEquals("a date that followed its series is not left more visible than it",
                 EventVisibility.PRIVATE,
                 agendaEventService.getEventById(followingDate.getId()).getVisibility());
  }

  /**
   * Legacy data. VISIBILITY is nullable by design, and a database whose
   * addColumn does not backfill leaves every pre-1.0.0-44 row null. The first
   * full save of such a date writes DEFAULT onto its row while its series stays
   * null; compared as two different values, that date would read as customised
   * and stay published when the series is made private — the organiser never
   * chose DEFAULT for it, updateEvent's normalisation did. Null means "not
   * masked" everywhere the column is honoured, so the merge reads it as
   * DEFAULT. The legacy state is reproduced through the storage, the one writer
   * that passes a null through.
   */
  @Test
  public void testLegacyNullVisibilityIsMergedAsDefault() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(event.clone(), creatorId, testuser1Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 1);
    Event legacyDate = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                        occurrences.get(0).getOccurrence().getId());
    restartTransaction();

    // The legacy state, written past the service: series and date both null
    Event nullSeries = agendaEventStorage.getEventById(series.getId());
    nullSeries.setVisibility(null);
    agendaEventStorage.updateEvent(nullSeries);
    Event nullDate = agendaEventStorage.getEventById(legacyDate.getId());
    nullDate.setVisibility(null);
    agendaEventStorage.updateEvent(nullDate);
    restartTransaction();
    assertNull("precondition: the stored series carries a legacy null",
               agendaEventStorage.getEventById(series.getId()).getVisibility());
    assertNull("precondition: so does the stored date",
               agendaEventStorage.getEventById(legacyDate.getId()).getVisibility());

    // A plain edit of that date — its room — normalises its own row to DEFAULT
    Event dateUpdate = agendaEventService.getEventById(legacyDate.getId(), ZoneOffset.UTC, creatorId).clone();
    dateUpdate.setLocation("room B");
    agendaEventService.updateEvent(dateUpdate,
                                   agendaEventAttendeeService.getEventAttendees(legacyDate.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    restartTransaction();
    assertEquals("precondition: the edited date now reads DEFAULT",
                 EventVisibility.DEFAULT,
                 agendaEventService.getEventById(legacyDate.getId()).getVisibility());
    assertNull("precondition: while its series is still null",
               agendaEventStorage.getEventById(series.getId()).getVisibility());

    // The organiser makes the series private
    Event seriesToMask = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
    seriesToMask.setVisibility(EventVisibility.PRIVATE);
    agendaEventService.updateEvent(seriesToMask,
                                   agendaEventAttendeeService.getEventAttendees(series.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);

    assertEquals("a date the organiser never made public follows its series into private",
                 EventVisibility.PRIVATE,
                 agendaEventService.getEventById(legacyDate.getId()).getVisibility());
  }

  /**
   * The mirror of the test above, and the reason the merged value is clamped
   * rather than written as it comes out of the merge: a date opened on its own
   * keeps that value through a change of the series — that is the rule — but
   * not through one that makes the event ineligible. Turning the series into a
   * date poll locks the series itself; a date left open would then be a state
   * the invariant forbids, on the very flag that decides who may answer.
   */
  @Test
  public void testDateOpenedOnItsOwnIsLockedWhenTheSeriesBecomesADatePoll() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    event.setOpen(false);
    Event series = createEvent(event.clone(), creatorId, testuser1Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 1);
    Event openedDate = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                        occurrences.get(0).getOccurrence().getId());
    restartTransaction();

    // That one date is opened, while its series stays locked
    Event openedUpdate = agendaEventService.getEventById(openedDate.getId(), ZoneOffset.UTC, creatorId).clone();
    openedUpdate.setOpen(true);
    agendaEventService.updateEvent(openedUpdate,
                                   agendaEventAttendeeService.getEventAttendees(openedDate.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    long spaceMemberNotInvited = Long.parseLong(testuser3Identity.getId());
    assertEquals("precondition: the date carries an open state of its own",
                 Boolean.TRUE,
                 agendaEventService.getEventById(openedDate.getId()).getOpen());
    assertTrue("precondition: while it is open, a member of the space may answer on that date",
               agendaEventAttendeeService.canRespondToEvent(agendaEventService.getEventById(openedDate.getId()),
                                                            spaceMemberNotInvited));
    restartTransaction();

    // The organiser then turns the series into a date poll
    Event seriesToUpdate = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
    List<EventDateOption> dateOptions =
                                      Arrays.asList(new EventDateOption(0, 0, start, start.plusHours(1), false, false, null),
                                                    new EventDateOption(0,
                                                                        0,
                                                                        start.plusDays(1),
                                                                        start.plusDays(1).plusHours(1),
                                                                        false,
                                                                        false,
                                                                        null));
    agendaEventService.updateEvent(seriesToUpdate,
                                   agendaEventAttendeeService.getEventAttendees(series.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   dateOptions,
                                   null,
                                   false,
                                   creatorId);

    assertEquals("the series itself is locked by the invariant",
                 Boolean.FALSE,
                 agendaEventService.getEventById(series.getId()).getOpen());
    Event storedDate = agendaEventService.getEventById(openedDate.getId());
    assertNotNull("the date individually modified is still there", storedDate);
    assertEquals("and the state it carried is clamped with it: an open date poll is another eXip",
                 Boolean.FALSE,
                 storedDate.getOpen());
    assertFalse("so the member of the space who could answer a moment ago no longer can",
                agendaEventAttendeeService.canRespondToEvent(storedDate, spaceMemberNotInvited));
  }

  /**
   * An open event never holds a person from outside the platform, a guest
   * invited by e-mail address (US06 of eXip 7.3.0.21). A creation or a save
   * that would leave one on an open event is refused, before it writes; a
   * locked event invites one, and opens once the last one is removed. An
   * already open event takes no new one, from a full save or from any other
   * caller of the attendee service.
   */
  @Test
  public void testAnOpenEventNeverHoldsAPersonFromOutsideThePlatform() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    Identity guest = identityManager.getOrCreateIdentity(AgendaGuestUserIdentityProvider.NAME, "outside-open@example.com");
    long guestId = Long.parseLong(guest.getId());

    Event openEvent = newEventInstance(start, start, true);
    openEvent.setCalendarId(spaceCalendar.getId());
    openEvent.setRecurrence(null);
    openEvent.setOpen(true);
    try {
      createEvent(openEvent.clone(), creatorId, testuser2Identity, guest);
      fail("An open event should not be created with a person from outside the platform");
    } catch (IllegalArgumentException e) {
      assertEquals("agenda.openEvent.externalGuestNotAllowed", e.getMessage());
    }

    Event lockedEvent = openEvent.clone();
    lockedEvent.setOpen(false);
    long eventId = createEvent(lockedEvent, creatorId, testuser2Identity, guest).getId();
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(eventId).getOpen());
    assertTrue("a locked event invites a person from outside the platform",
               agendaEventAttendeeService.isEventAttendee(eventId, guestId));

    try {
      agendaEventService.updateEventFields(eventId, getFields("open", "true"), false, false, creatorId);
      fail("An event a person from outside the platform is invited to should not be opened by a patch");
    } catch (IllegalArgumentException e) {
      assertEquals("agenda.openEvent.externalGuestsInvited", e.getMessage());
    }
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(eventId).getOpen());

    List<EventAttendee> attendees = agendaEventAttendeeService.getEventAttendees(eventId).getEventAttendees();
    try {
      updateOpen(eventId, attendees, creatorId);
      fail("An event a person from outside the platform is invited to should not be opened by a full save");
    } catch (IllegalArgumentException e) {
      assertEquals("agenda.openEvent.externalGuestsInvited", e.getMessage());
    }
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(eventId).getOpen());

    List<EventAttendee> withoutGuest = attendees.stream().filter(attendee -> attendee.getIdentityId() != guestId).toList();
    updateOpen(eventId, withoutGuest, creatorId);
    assertEquals("the last one removed, the event opens", Boolean.TRUE, agendaEventService.getEventById(eventId).getOpen());

    List<EventAttendee> withGuest = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(eventId).getEventAttendees());
    withGuest.add(new EventAttendee(0, eventId, guestId, null));
    try {
      updateOpen(eventId, withGuest, creatorId);
      fail("An open event should not take a person from outside the platform from a full save");
    } catch (IllegalArgumentException e) {
      assertEquals("agenda.openEvent.externalGuestNotAllowed", e.getMessage());
    }
    try {
      agendaEventAttendeeService.saveEventAttendees(agendaEventService.getEventById(eventId), withGuest, creatorId, false, false, null);
      fail("An open event should not take a person from outside the platform from the attendee service");
    } catch (IllegalArgumentException e) {
      assertEquals("agenda.openEvent.externalGuestNotAllowed", e.getMessage());
    }
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(eventId).getOpen());
    assertFalse(agendaEventAttendeeService.isEventAttendee(eventId, guestId));
  }

  /**
   * The people a series gains reach each of its dates: a save of the series
   * that would take a person from outside the platform to a date opened on its
   * own is refused, and a series opened with all its dates leaves locked a
   * date that holds one of its own. A date of a locked series that invites one
   * is not created open with the series' attendees.
   */
  @Test
  public void testASeriesTakesAPersonFromOutsideThePlatformToNoOpenDate() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    Identity guest = identityManager.getOrCreateIdentity(AgendaGuestUserIdentityProvider.NAME, "outside-dates@example.com");
    long guestId = Long.parseLong(guest.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    event.setOpen(false);
    Event series = createEvent(event.clone(), creatorId, testuser1Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(3), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 3);
    Event openDate = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                      occurrences.get(0).getOccurrence().getId());
    Event guestDate = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                       occurrences.get(1).getOccurrence().getId());
    agendaEventService.updateEventFields(openDate.getId(), getFields("open", "true"), false, false, creatorId);
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(openDate.getId()).getOpen());

    List<EventAttendee> seriesWithGuest = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(series.getId())
                                                                                    .getEventAttendees());
    seriesWithGuest.add(new EventAttendee(0, series.getId(), guestId, null));
    Event seriesUpdate = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
    try {
      agendaEventService.updateEvent(seriesUpdate,
                                     seriesWithGuest,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     false,
                                     creatorId);
      fail("A series should not take a person from outside the platform to a date opened on its own");
    } catch (IllegalArgumentException e) {
      assertEquals("agenda.openEvent.externalGuestNotAllowed", e.getMessage());
    }
    assertFalse(agendaEventAttendeeService.isEventAttendee(series.getId(), guestId));
    assertFalse(agendaEventAttendeeService.isEventAttendee(openDate.getId(), guestId));

    List<EventAttendee> dateWithGuest = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(guestDate.getId())
                                                                                  .getEventAttendees());
    dateWithGuest.add(new EventAttendee(0, guestDate.getId(), guestId, null));
    agendaEventService.updateEvent(agendaEventService.getEventById(guestDate.getId(), ZoneOffset.UTC, creatorId).clone(),
                                   dateWithGuest,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    agendaEventService.updateEventFields(series.getId(), getFields("open", "true"), true, false, creatorId);
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(series.getId()).getOpen());
    assertEquals("a date holding a person from outside the platform stays locked",
                 Boolean.FALSE,
                 agendaEventService.getEventById(guestDate.getId()).getOpen());
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(openDate.getId()).getOpen());
  }

  /**
   * A date that is over keeps its answers, and the attendee service decides
   * nothing there: the series itself refuses, before it writes, to take a
   * person from outside the platform to such a date opened on its own.
   */
  @Test
  public void testASeriesTakesAPersonFromOutsideThePlatformToNoOpenDateThatIsOver() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().minusDays(5).withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    Identity guest = identityManager.getOrCreateIdentity(AgendaGuestUserIdentityProvider.NAME, "outside-over@example.com");
    long guestId = Long.parseLong(guest.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    event.setOpen(false);
    Event series = createEvent(event.clone(), creatorId, testuser1Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(3), ZoneOffset.UTC, 0);
    Event overDate = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                      occurrences.get(0).getOccurrence().getId());
    agendaEventService.updateEventFields(overDate.getId(), getFields("open", "true"), false, false, creatorId);
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(overDate.getId()).getOpen());

    List<EventAttendee> seriesWithGuest = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(series.getId())
                                                                                    .getEventAttendees());
    seriesWithGuest.add(new EventAttendee(0, series.getId(), guestId, null));
    try {
      agendaEventService.updateEvent(agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone(),
                                     seriesWithGuest,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     false,
                                     creatorId);
      fail("A series should not take a person from outside the platform to a date over opened on its own");
    } catch (IllegalArgumentException e) {
      assertEquals("agenda.openEvent.externalGuestNotAllowed", e.getMessage());
    }
    assertFalse(agendaEventAttendeeService.isEventAttendee(overDate.getId(), guestId));
  }

  /**
   * A move of dates under a second series, the split of an older client or of
   * an integrator in three calls, takes to the dates it moves the people of
   * the second series the first did not hold, on a date that is over too: it
   * is refused before it writes when one of them is from outside the platform
   * and such a date was opened on its own, which keeps its series and never
   * holds them.
   */
  @Test
  public void testAMoveOfDatesTakesAPersonFromOutsideThePlatformToNoDateOpenedOnItsOwn() throws Exception { // NOSONAR
    long creatorId = Long.parseLong(testuser1Identity.getId());
    Identity guest = identityManager.getOrCreateIdentity(AgendaGuestUserIdentityProvider.NAME, "outside-moved@example.com");
    long guestId = Long.parseLong(guest.getId());
    for (boolean over : new boolean[] { false, true }) {
      ZonedDateTime day = over ? ZonedDateTime.now(ZoneOffset.UTC).minusDays(5) : ZonedDateTime.now(ZoneOffset.UTC).plusDays(3);
      ZonedDateTime start = day.withHour(9).withMinute(0).withSecond(0).withNano(0);
      Event event = newEventInstance(start, start.plusHours(1), false);
      event.setCalendarId(spaceCalendar.getId());
      event.setOpen(false);
      event.getRecurrence().setUntil(start.plusDays(6).toLocalDate());
      Event first = createEvent(event.clone(), creatorId, testuser1Identity);
      List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(first, start, start.plusDays(7), ZoneOffset.UTC, 0);
      ZonedDateTime splitDate = occurrences.get(3).getOccurrence().getId();
      Event openDate = agendaEventService.saveEventExceptionalOccurrence(first.getId(), splitDate);
      agendaEventService.updateEventFields(openDate.getId(), getFields("open", "true"), false, false, creatorId);
      Event continuation = agendaEventService.getEventById(first.getId(), ZoneOffset.UTC, creatorId).clone();
      continuation.setId(0);
      continuation.setStart(occurrences.get(3).getStart());
      continuation.setEnd(occurrences.get(3).getEnd());
      Event second = createEvent(continuation, creatorId, testuser1Identity, guest);
      restartTransaction();
      String context = "over: " + over;
      assertEquals(context, Boolean.FALSE, agendaEventService.getEventById(second.getId()).getOpen());

      RecordingStatementInspector.start();
      List<RecordingStatementInspector.RecordedStatement> statements;
      try {
        agendaEventService.moveExceptionalOccurrences(first.getId(), second.getId(), splitDate, creatorId);
        fail(context + ": a move should not take a person from outside the platform to a date opened on its own");
      } catch (IllegalArgumentException e) {
        assertEquals(context, "agenda.openEvent.externalGuestNotAllowed", e.getMessage());
      } finally {
        statements = RecordingStatementInspector.stop();
      }
      restartTransaction();

      List<String> writes = statements.stream()
                                      .map(statement -> statement.sql().trim().toLowerCase())
                                      .filter(sql -> sql.startsWith("insert") || sql.startsWith("update") || sql.startsWith("delete"))
                                      .toList();
      assertTrue(context + ", written before the refusal: " + writes, writes.isEmpty());
      Event stored = agendaEventService.getEventById(openDate.getId());
      assertEquals(context, first.getId(), stored.getParentId());
      assertEquals(context, Boolean.TRUE, stored.getOpen());
      assertFalse(context, agendaEventAttendeeService.isEventAttendee(openDate.getId(), guestId));
    }
  }

  /**
   * The merge of the dates moved goes over the dates the second series holds
   * of its own as well, and gives each the people it holds that the first
   * did not: a date of the second series the person from outside the
   * platform was removed from alone, then opened on its own, would get them
   * back. Refused before the first write, on a date that is over too.
   */
  @Test
  public void testAMoveOfDatesTakesAPersonFromOutsideThePlatformToNoDateOfTheSecondSeriesOpenedOnItsOwn() throws Exception { // NOSONAR
    long creatorId = Long.parseLong(testuser1Identity.getId());
    Identity guest = identityManager.getOrCreateIdentity(AgendaGuestUserIdentityProvider.NAME, "outside-second@example.com");
    long guestId = Long.parseLong(guest.getId());
    for (boolean over : new boolean[] { false, true }) {
      ZonedDateTime day = over ? ZonedDateTime.now(ZoneOffset.UTC).minusDays(8) : ZonedDateTime.now(ZoneOffset.UTC).plusDays(3);
      ZonedDateTime start = day.withHour(9).withMinute(0).withSecond(0).withNano(0);
      Event event = newEventInstance(start, start.plusHours(1), false);
      event.setCalendarId(spaceCalendar.getId());
      event.setOpen(false);
      event.getRecurrence().setUntil(start.plusDays(6).toLocalDate());
      Event first = createEvent(event.clone(), creatorId, testuser1Identity);
      List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(first, start, start.plusDays(7), ZoneOffset.UTC, 0);
      ZonedDateTime splitDate = occurrences.get(3).getOccurrence().getId();
      Event continuation = agendaEventService.getEventById(first.getId(), ZoneOffset.UTC, creatorId).clone();
      continuation.setId(0);
      continuation.setStart(occurrences.get(3).getStart());
      continuation.setEnd(occurrences.get(3).getEnd());
      Event second = createEvent(continuation, creatorId, testuser1Identity, guest);
      Event ownDate = agendaEventService.saveEventExceptionalOccurrence(second.getId(), occurrences.get(5).getOccurrence().getId());
      List<EventAttendee> withoutGuest = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(ownDate.getId())
                                                                                  .getEventAttendees());
      withoutGuest.removeIf(attendee -> attendee.getIdentityId() == guestId);
      updateOpen(ownDate.getId(), withoutGuest, creatorId);
      restartTransaction();
      String context = "over: " + over;
      // With no date to move, there is no merge, and nothing reaches that date
      assertEquals(context,
                   Collections.emptyList(),
                   agendaEventService.moveExceptionalOccurrences(first.getId(), second.getId(), splitDate, creatorId));
      restartTransaction();
      // A date of the first series the move takes along, customised, not open
      Event movedDate = agendaEventService.saveEventExceptionalOccurrence(first.getId(), splitDate);
      agendaEventService.updateEventFields(movedDate.getId(), getFields("summary", "A date of its own"), false, false, creatorId);
      restartTransaction();
      assertEquals(context, Boolean.TRUE, agendaEventService.getEventById(ownDate.getId()).getOpen());
      assertFalse(context, agendaEventAttendeeService.isEventAttendee(ownDate.getId(), guestId));
      assertEquals(context, Boolean.FALSE, agendaEventService.getEventById(movedDate.getId()).getOpen());

      RecordingStatementInspector.start();
      List<RecordingStatementInspector.RecordedStatement> statements;
      try {
        agendaEventService.moveExceptionalOccurrences(first.getId(), second.getId(), splitDate, creatorId);
        fail(context + ": a move should not take a person from outside the platform to a date of the second series opened on its own");
      } catch (IllegalArgumentException e) {
        assertEquals(context, "agenda.openEvent.externalGuestNotAllowed", e.getMessage());
      } finally {
        statements = RecordingStatementInspector.stop();
      }
      restartTransaction();

      List<String> writes = statements.stream()
                                      .map(statement -> statement.sql().trim().toLowerCase())
                                      .filter(sql -> sql.startsWith("insert") || sql.startsWith("update") || sql.startsWith("delete"))
                                      .toList();
      assertTrue(context + ", written before the refusal: " + writes, writes.isEmpty());
      assertEquals(context, first.getId(), agendaEventService.getEventById(movedDate.getId()).getParentId());
      Event stored = agendaEventService.getEventById(ownDate.getId());
      assertEquals(context, second.getId(), stored.getParentId());
      assertEquals(context, Boolean.TRUE, stored.getOpen());
      assertFalse(context, agendaEventAttendeeService.isEventAttendee(ownDate.getId(), guestId));
    }
  }

  /**
   * A series stored open with a person from outside the platform, as one
   * could be before such people were kept out of open events, is not written
   * by a move of dates under it: a move that moves nothing is not refused,
   * and one that moves a date following the series, which would open it
   * with that person, is, the person from outside the platform the date held
   * leaving it with the first series.
   */
  @Test
  public void testAMoveOfDatesUnderASeriesStoredOpenWithAPersonFromOutsideThePlatformJudgesOnlyItsDates() throws Exception { // NOSONAR
    long creatorId = Long.parseLong(testuser1Identity.getId());
    Identity guest = identityManager.getOrCreateIdentity(AgendaGuestUserIdentityProvider.NAME, "outside-stored-open@example.com");
    long guestId = Long.parseLong(guest.getId());
    Identity firstGuest = identityManager.getOrCreateIdentity(AgendaGuestUserIdentityProvider.NAME, "outside-first-series@example.com");
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setCalendarId(spaceCalendar.getId());
    event.setOpen(false);
    event.getRecurrence().setUntil(start.plusDays(6).toLocalDate());
    Event first = createEvent(event.clone(), creatorId, testuser1Identity, firstGuest);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(first, start, start.plusDays(7), ZoneOffset.UTC, 0);
    ZonedDateTime splitDate = occurrences.get(3).getOccurrence().getId();
    Event continuation = agendaEventService.getEventById(first.getId(), ZoneOffset.UTC, creatorId).clone();
    continuation.setId(0);
    continuation.setStart(occurrences.get(3).getStart());
    continuation.setEnd(occurrences.get(3).getEnd());
    Event second = createEvent(continuation, creatorId, testuser1Identity, guest);
    Event storedOpen = agendaEventStorage.getEventById(second.getId());
    storedOpen.setOpen(true);
    agendaEventStorage.updateEvent(storedOpen);
    restartTransaction();
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(second.getId()).getOpen());
    assertTrue(agendaEventAttendeeService.isEventAttendee(second.getId(), guestId));

    assertEquals(Collections.emptyList(),
                 agendaEventService.moveExceptionalOccurrences(first.getId(), second.getId(), splitDate, creatorId));
    restartTransaction();

    Event movedDate = agendaEventService.saveEventExceptionalOccurrence(first.getId(), splitDate);
    agendaEventService.updateEventFields(movedDate.getId(), getFields("summary", "A date of its own"), false, false, creatorId);
    restartTransaction();
    assertTrue(agendaEventAttendeeService.isEventAttendee(movedDate.getId(), Long.parseLong(firstGuest.getId())));
    RecordingStatementInspector.start();
    List<RecordingStatementInspector.RecordedStatement> statements;
    try {
      agendaEventService.moveExceptionalOccurrences(first.getId(), second.getId(), splitDate, creatorId);
      fail("a move should not take a person from outside the platform to a date it opens with its series");
    } catch (IllegalArgumentException e) {
      assertEquals("agenda.openEvent.externalGuestNotAllowed", e.getMessage());
    } finally {
      statements = RecordingStatementInspector.stop();
    }
    restartTransaction();
    List<String> writes = statements.stream()
                                    .map(statement -> statement.sql().trim().toLowerCase())
                                    .filter(sql -> sql.startsWith("insert") || sql.startsWith("update") || sql.startsWith("delete"))
                                    .toList();
    assertTrue("written before the refusal: " + writes, writes.isEmpty());
    assertEquals(first.getId(), agendaEventService.getEventById(movedDate.getId()).getParentId());
    assertFalse(agendaEventAttendeeService.isEventAttendee(movedDate.getId(), guestId));
  }

  /**
   * A move of dates writes no series: the merge compares the two rules as
   * they are stored, and so does the guard, a rule stored in a form the
   * storage no longer writes included. Two series with the same times and
   * the same rule stored so keep a date opened on its own under a day the
   * rule does not give, which the person from outside the platform the
   * second holds would reach: refused before any write.
   */
  @Test
  public void testAMoveOfDatesComparesTheRulesAsStored() throws Exception { // NOSONAR
    long creatorId = Long.parseLong(testuser1Identity.getId());
    Identity guest = identityManager.getOrCreateIdentity(AgendaGuestUserIdentityProvider.NAME, "outside-rule-stored@example.com");
    long guestId = Long.parseLong(guest.getId());
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withHour(9).withMinute(0).withSecond(0).withNano(0);
    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setCalendarId(spaceCalendar.getId());
    event.setOpen(false);
    event.getRecurrence().setUntil(null);
    event.getRecurrence().setCount(7);
    Event first = createEvent(event.clone(), creatorId, testuser1Identity);
    Event second = createEvent(event.clone(), creatorId, testuser1Identity, guest);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(first, start, start.plusDays(7), ZoneOffset.UTC, 0);
    Event openDate = agendaEventService.saveEventExceptionalOccurrence(first.getId(), occurrences.get(5).getOccurrence().getId());
    agendaEventService.updateEventFields(openDate.getId(), getFields("open", "true"), false, false, creatorId);
    // Stored under a day the rule does not give
    Event row = agendaEventStorage.getEventById(openDate.getId());
    row.getOccurrence().setId(occurrences.get(5).getOccurrence().getId().plusDays(9));
    agendaEventStorage.updateEvent(row);
    // Both rules stored in a form the storage no longer writes, the same one
    EventRecurrenceDAO recurrenceDAO = container.getComponentInstanceOfType(EventRecurrenceDAO.class);
    for (Event series : List.of(first, second)) {
      EventRecurrenceEntity recurrence = recurrenceDAO.find(agendaEventService.getEventById(series.getId()).getRecurrence().getId());
      recurrence.setRrule(recurrence.getRrule() + ";WKST=MO");
      recurrenceDAO.update(recurrence);
      // Drops the series read before from the cache
      saveCapacityReachedDate(series.getId(), null);
    }
    restartTransaction();
    String firstRule = agendaEventService.getEventById(first.getId()).getRecurrence().getRrule();
    assertTrue(firstRule, firstRule.endsWith(";WKST=MO"));
    assertEquals(firstRule, agendaEventService.getEventById(second.getId()).getRecurrence().getRrule());

    RecordingStatementInspector.start();
    List<RecordingStatementInspector.RecordedStatement> statements;
    try {
      agendaEventService.moveExceptionalOccurrences(first.getId(),
                                                    second.getId(),
                                                    occurrences.get(3).getOccurrence().getId(),
                                                    creatorId);
      fail("a move should not take a person from outside the platform to a date opened on its own the merge keeps");
    } catch (IllegalArgumentException e) {
      assertEquals("agenda.openEvent.externalGuestNotAllowed", e.getMessage());
    } finally {
      statements = RecordingStatementInspector.stop();
    }
    restartTransaction();
    List<String> writes = statements.stream()
                                    .map(statement -> statement.sql().trim().toLowerCase())
                                    .filter(sql -> sql.startsWith("insert") || sql.startsWith("update") || sql.startsWith("delete"))
                                    .toList();
    assertTrue("written before the refusal: " + writes, writes.isEmpty());
    assertEquals(first.getId(), agendaEventService.getEventById(openDate.getId()).getParentId());
    assertFalse(agendaEventAttendeeService.isEventAttendee(openDate.getId(), guestId));
  }

  /**
   * A full save of a locked series judges its dates against the rule the
   * storage writes from the fields sent, whatever rule string came with them:
   * none, as from REST, on a series whose rule is unchanged, so that a date
   * opened on its own under an identifier the rule gives no date for, which
   * the merge keeps, refuses the person from outside the platform added; the
   * one read before the series was cut in place, so that the date opened on
   * its own the series no longer gives, which the merge deletes, lets the
   * save add them.
   */
  @Test
  public void testASeriesSaveJudgesItsDatesOnTheRuleItWrites() throws Exception { // NOSONAR
    long creatorId = Long.parseLong(testuser1Identity.getId());
    Identity guest = identityManager.getOrCreateIdentity(AgendaGuestUserIdentityProvider.NAME, "outside-rule-written@example.com");
    long guestId = Long.parseLong(guest.getId());
    for (boolean cut : new boolean[] { false, true }) {
      ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withHour(9).withMinute(0).withSecond(0).withNano(0);
      Event event = newEventInstance(start, start.plusHours(1), false);
      event.setCalendarId(spaceCalendar.getId());
      event.setOpen(false);
      event.getRecurrence().setUntil(null);
      event.getRecurrence().setCount(7);
      Event series = createEvent(event.clone(), creatorId, testuser1Identity);
      List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(7), ZoneOffset.UTC, 0);
      Event openDate = agendaEventService.saveEventExceptionalOccurrence(series.getId(), occurrences.get(5).getOccurrence().getId());
      agendaEventService.updateEventFields(openDate.getId(), getFields("open", "true"), false, false, creatorId);
      if (!cut) {
        // Stored under a day the rule does not give
        Event row = agendaEventStorage.getEventById(openDate.getId());
        row.getOccurrence().setId(occurrences.get(5).getOccurrence().getId().plusDays(9));
        agendaEventStorage.updateEvent(row);
      }
      restartTransaction();
      String context = cut ? "cut in place" : "no rule sent";

      Event update = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
      if (cut) {
        update.getRecurrence().setCount(4);
      } else {
        update.getRecurrence().setRrule(null);
      }
      List<EventAttendee> attendees = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(series.getId())
                                                                                .getEventAttendees());
      attendees.add(new EventAttendee(0, series.getId(), guestId, null));
      RecordingStatementInspector.start();
      List<RecordingStatementInspector.RecordedStatement> statements;
      try {
        agendaEventService.updateEvent(update,
                                       attendees,
                                       Collections.emptyList(),
                                       Collections.emptyList(),
                                       null,
                                       null,
                                       false,
                                       creatorId);
        assertTrue(context + ": the save should be refused", cut);
      } catch (IllegalArgumentException e) {
        assertFalse(context + ": refused with " + e.getMessage(), cut);
        assertEquals(context, "agenda.openEvent.externalGuestNotAllowed", e.getMessage());
      } finally {
        statements = RecordingStatementInspector.stop();
      }
      restartTransaction();

      if (cut) {
        assertNull(context, agendaEventService.getEventById(openDate.getId()));
        assertTrue(context, agendaEventAttendeeService.isEventAttendee(series.getId(), guestId));
      } else {
        List<String> writes = statements.stream()
                                        .map(statement -> statement.sql().trim().toLowerCase())
                                        .filter(sql -> sql.startsWith("insert") || sql.startsWith("update")
                                            || sql.startsWith("delete"))
                                        .toList();
        assertTrue(context + ", written before the refusal: " + writes, writes.isEmpty());
        assertEquals(context, Boolean.TRUE, agendaEventService.getEventById(openDate.getId()).getOpen());
        assertFalse(context, agendaEventAttendeeService.isEventAttendee(openDate.getId(), guestId));
      }
    }
  }

  /**
   * A save of a locked series that removes its person from outside the
   * platform and opens it opens with it a date individually modified that
   * held a copy of them: the guest leaves that date in the same save.
   */
  @Test
  public void testASeriesOpenedWithoutItsPersonFromOutsideThePlatformOpensItsDates() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    Identity guest = identityManager.getOrCreateIdentity(AgendaGuestUserIdentityProvider.NAME, "outside-removed@example.com");
    long guestId = Long.parseLong(guest.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    event.setOpen(false);
    Event series = createEvent(event.clone(), creatorId, testuser1Identity, guest);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(3), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 2);
    Event date = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                  occurrences.get(1).getOccurrence().getId());
    agendaEventService.updateEventFields(date.getId(), getFields("summary", "A date of its own"), false, false, creatorId);
    assertTrue(agendaEventAttendeeService.isEventAttendee(date.getId(), guestId));

    List<EventAttendee> seriesWithoutGuest = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(series.getId())
                                                                                      .getEventAttendees());
    seriesWithoutGuest.removeIf(attendee -> attendee.getIdentityId() == guestId);
    updateOpen(series.getId(), seriesWithoutGuest, creatorId);

    assertEquals(Boolean.TRUE, agendaEventService.getEventById(series.getId()).getOpen());
    assertFalse(agendaEventAttendeeService.isEventAttendee(date.getId(), guestId));
    assertEquals("a date whose guest leaves with the series' is opened with it",
                 Boolean.TRUE,
                 agendaEventService.getEventById(date.getId()).getOpen());
  }

  /**
   * A date of a locked series that invites a person from outside the platform,
   * saved on its own with the padlock open and no list of its own, takes the
   * series' attendees for that date: it is not opened. One of the series'
   * dates first gets its row, the series' copy, and its save is refused as an
   * opening; a date the series does not give is created with the series'
   * attendees, and refused as an addition, before any row is written.
   */
  @Test
  public void testADateTakingAPersonFromOutsideThePlatformFromItsSeriesIsNotOpened() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    Identity guest = identityManager.getOrCreateIdentity(AgendaGuestUserIdentityProvider.NAME, "outside-date@example.com");

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    event.setOpen(false);
    Event series = createEvent(event.clone(), creatorId, testuser1Identity, guest);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(3), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 2);

    try {
      createOpenDate(series, occurrences.get(1).getOccurrence().getId(), creatorId);
      fail("A date taking a person from outside the platform from its series should not be opened");
    } catch (IllegalArgumentException e) {
      assertEquals("agenda.openEvent.externalGuestsInvited", e.getMessage());
    }

    ZonedDateTime otherDate = occurrences.get(occurrences.size() - 1).getOccurrence().getId().plusDays(5);
    try {
      createOpenDate(series, otherDate, creatorId);
      fail("A date taking a person from outside the platform from its series should not be created open");
    } catch (IllegalArgumentException e) {
      assertEquals("agenda.openEvent.externalGuestNotAllowed", e.getMessage());
    }
    assertNull(agendaEventService.getExceptionalOccurrenceEvent(series.getId(), otherDate));
  }

  private void createOpenDate(Event series, ZonedDateTime occurrenceId, long userIdentityId) throws Exception {
    Event date = agendaEventService.getEventById(series.getId()).clone();
    date.setId(0);
    date.setParentId(series.getId());
    date.setRecurrence(null);
    date.setOccurrence(new EventOccurrence(occurrenceId));
    date.setOpen(true);
    agendaEventService.createEvent(date,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   userIdentityId);
  }

  private void updateOpen(long eventId, List<EventAttendee> attendees, long userIdentityId) throws Exception {
    Event update = agendaEventService.getEventById(eventId, ZoneOffset.UTC, userIdentityId).clone();
    update.setOpen(true);
    agendaEventService.updateEvent(update,
                                   attendees,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   userIdentityId);
  }

  /**
   * An open event excludes "participants can modify the event" and
   * "participants can invite". Answering an open event writes a full attendee
   * row, and either
   * permission would hand the edit, delete or invite right to whoever clicks
   * Yes, Maybe or No on an event they were not invited to. Both directions,
   * both flags, on the three write paths: creation and full save resolve the
   * conflict by keeping the permission and locking; a patch is refused, with a
   * code of its own for each direction.
   */
  @Test
  public void testOpenEventExcludesTheAttendeePermissions() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());

    // Created with both: the permission is kept, the flag yields
    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    event.setRecurrence(null);
    event.setOpen(true);
    event.setAllowAttendeeToUpdate(true);
    Event created = createEvent(event.clone(), creatorId, testuser2Identity);
    Event stored = agendaEventService.getEventById(created.getId());
    assertEquals(Boolean.FALSE, stored.getOpen());
    assertTrue(stored.isAllowAttendeeToUpdate());

    // The invite permission alone excludes it as well
    Event inviteEvent = newEventInstance(start, start, true);
    inviteEvent.setCalendarId(spaceCalendar.getId());
    inviteEvent.setRecurrence(null);
    inviteEvent.setOpen(true);
    inviteEvent.setAllowAttendeeToInvite(true);
    Event createdInvite = createEvent(inviteEvent.clone(), creatorId, testuser2Identity);
    stored = agendaEventService.getEventById(createdInvite.getId());
    assertEquals(Boolean.FALSE, stored.getOpen());
    assertFalse(stored.isAllowAttendeeToUpdate());
    assertTrue(stored.isAllowAttendeeToInvite());

    // An open event, whose creator then allows modification through a full
    // save that does not state the flag: the save locks it, and the audit
    // reports the toggle the payload never asked for
    Event openEvent = newEventInstance(start, start, true);
    openEvent.setCalendarId(spaceCalendar.getId());
    openEvent.setRecurrence(null);
    openEvent.setOpen(true);
    long openId = createEvent(openEvent.clone(), creatorId, testuser2Identity).getId();
    assertEquals(Boolean.TRUE, agendaEventService.getEventById(openId).getOpen());
    Event update = agendaEventService.getEventById(openId, ZoneOffset.UTC, creatorId).clone();
    update.setAllowAttendeeToUpdate(true);
    update.setOpen(null);
    eventUpdateReference.set(null);
    agendaEventService.updateEvent(update,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    stored = agendaEventService.getEventById(openId);
    assertEquals(Boolean.FALSE, stored.getOpen());
    assertTrue(stored.isAllowAttendeeToUpdate());
    assertTrue("inviting follows modifying on a full save", stored.isAllowAttendeeToInvite());
    assertNotNull(eventUpdateReference.get());
    assertTrue(eventUpdateReference.get().hasModification(AgendaEventModificationType.OPEN_UPDATED));

    // A patch that opens it while a permission is on is refused ...
    try {
      agendaEventService.updateEventFields(openId, getFields("open", "true"), false, false, creatorId);
      fail("An event whose participants may modify it should not be opened");
    } catch (IllegalArgumentException e) {
      assertEquals("agenda.openEvent.notAllowed", e.getMessage());
    }
    assertEquals(Boolean.FALSE, agendaEventService.getEventById(openId).getOpen());

    // ... and accepted once the same patch switches both permissions off
    Map<String, List<String>> fields = getFields("open", "true");
    fields.put("allowAttendeeToUpdate", Collections.singletonList("false"));
    fields.put("allowAttendeeToInvite", Collections.singletonList("false"));
    agendaEventService.updateEventFields(openId, fields, false, false, creatorId);
    stored = agendaEventService.getEventById(openId);
    assertEquals(Boolean.TRUE, stored.getOpen());
    assertFalse(stored.isAllowAttendeeToUpdate());
    assertFalse(stored.isAllowAttendeeToInvite());

    // The other direction: a patch that allows either permission while the
    // event stays open is refused, with its own code, and writes nothing
    for (String permission : Arrays.asList("allowAttendeeToUpdate", "allowAttendeeToInvite")) {
      try {
        agendaEventService.updateEventFields(openId, getFields(permission, "true"), false, false, creatorId);
        fail("The participants of an open event should not be allowed to " + permission);
      } catch (IllegalArgumentException e) {
        assertEquals("agenda.openEvent.attendeePermissionNotAllowed", e.getMessage());
      }
      stored = agendaEventService.getEventById(openId);
      assertEquals(Boolean.TRUE, stored.getOpen());
      assertFalse(permission, stored.isAllowAttendeeToUpdate());
      assertFalse(permission, stored.isAllowAttendeeToInvite());
    }

    // A patch that locks and allows at once is consistent, and accepted
    fields = getFields("open", "false");
    fields.put("allowAttendeeToInvite", Collections.singletonList("true"));
    agendaEventService.updateEventFields(openId, fields, false, false, creatorId);
    stored = agendaEventService.getEventById(openId);
    assertEquals(Boolean.FALSE, stored.getOpen());
    assertTrue(stored.isAllowAttendeeToInvite());
  }

  /**
   * The participant permissions are the creator's to grant, and another editor
   * keeps the stored values on a full save — which, with the exclusion, would
   * leave an event whose invite permission was left on impossible to open for
   * a space manager: the stored value would stay and the invariant would drop
   * the opening without a word. Opening clears that permission for whoever may
   * open the event; it never raises it.
   */
  @Test
  public void testAnEditorWhoIsNotTheCreatorOpensAnEventWhoseInvitePermissionWasLeftOn() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    long managerId = Long.parseLong(identityManager.getOrCreateIdentity(OrganizationIdentityProvider.NAME, "root").getId());

    // Locked, with the invite permission on and the modify permission off: the
    // state the one-way watcher used to leave behind
    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    event.setRecurrence(null);
    event.setAllowAttendeeToInvite(true);
    long eventId = createEvent(event.clone(), creatorId, testuser2Identity).getId();
    Event stored = agendaEventService.getEventById(eventId);
    assertEquals(Boolean.FALSE, stored.getOpen());
    assertTrue(stored.isAllowAttendeeToInvite());
    assertFalse(stored.isAllowAttendeeToUpdate());
    assertTrue("precondition: a space manager who is not the creator may update the event",
               agendaEventService.canUpdateEvent(stored, managerId));
    assertNotEquals(creatorId, managerId);

    // The manager opens it as the hosts do, the invite permission cleared with the flag
    Event opening = agendaEventService.getEventById(eventId, ZoneOffset.UTC, managerId).clone();
    opening.setOpen(true);
    opening.setAllowAttendeeToInvite(false);
    agendaEventService.updateEvent(opening,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   managerId);
    stored = agendaEventService.getEventById(eventId);
    assertEquals("the opening is stored", Boolean.TRUE, stored.getOpen());
    assertFalse("and the invite permission is cleared with it", stored.isAllowAttendeeToInvite());

    // Never a raise: the same manager cannot give the permission back, opening or not
    Event raising = agendaEventService.getEventById(eventId, ZoneOffset.UTC, managerId).clone();
    raising.setAllowAttendeeToInvite(true);
    agendaEventService.updateEvent(raising,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   managerId);
    stored = agendaEventService.getEventById(eventId);
    assertFalse("a non-creator does not raise a participant permission", stored.isAllowAttendeeToInvite());
    assertEquals(Boolean.TRUE, stored.getOpen());

    // The modify permission keeps the creator-only rule: an event the creator
    // left with it on stays as it is for the manager, so the opening yields
    Event modifiable = newEventInstance(start, start, true);
    modifiable.setCalendarId(spaceCalendar.getId());
    modifiable.setRecurrence(null);
    modifiable.setAllowAttendeeToUpdate(true);
    long modifiableId = createEvent(modifiable.clone(), creatorId, testuser2Identity).getId();
    Event openingModifiable = agendaEventService.getEventById(modifiableId, ZoneOffset.UTC, managerId).clone();
    openingModifiable.setOpen(true);
    openingModifiable.setAllowAttendeeToUpdate(false);
    openingModifiable.setAllowAttendeeToInvite(false);
    agendaEventService.updateEvent(openingModifiable,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   managerId);
    stored = agendaEventService.getEventById(modifiableId);
    assertTrue("the modify permission is the creator's", stored.isAllowAttendeeToUpdate());
    assertEquals("so the event stays locked", Boolean.FALSE, stored.getOpen());
  }

  /**
   * The third leg of the same exclusion: a date opened on its own is clamped
   * when a save of its series allows the participants to modify the event — the
   * permission is merged onto the date like every other property, and the flag
   * canRespondToEvent reads must not survive it there.
   */
  @Test
  public void testDateOpenedOnItsOwnIsLockedWhenTheSeriesAllowsItsAttendeesToModify() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    event.setOpen(false);
    Event series = createEvent(event.clone(), creatorId, testuser1Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 1);
    Event openedDate = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                        occurrences.get(0).getOccurrence().getId());
    restartTransaction();

    Event openedUpdate = agendaEventService.getEventById(openedDate.getId(), ZoneOffset.UTC, creatorId).clone();
    openedUpdate.setOpen(true);
    agendaEventService.updateEvent(openedUpdate,
                                   agendaEventAttendeeService.getEventAttendees(openedDate.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    long spaceMemberNotInvited = Long.parseLong(testuser3Identity.getId());
    assertEquals("precondition: the date carries an open state of its own",
                 Boolean.TRUE,
                 agendaEventService.getEventById(openedDate.getId()).getOpen());
    assertTrue("precondition: while it is open, a member of the space may answer on that date",
               agendaEventAttendeeService.canRespondToEvent(agendaEventService.getEventById(openedDate.getId()),
                                                            spaceMemberNotInvited));
    restartTransaction();

    // The organiser then allows the participants of the series to modify it
    Event seriesToUpdate = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
    seriesToUpdate.setAllowAttendeeToUpdate(true);
    agendaEventService.updateEvent(seriesToUpdate,
                                   agendaEventAttendeeService.getEventAttendees(series.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);

    assertTrue("the series carries the permission", agendaEventService.getEventById(series.getId()).isAllowAttendeeToUpdate());
    Event storedDate = agendaEventService.getEventById(openedDate.getId());
    assertNotNull("the date individually modified is still there", storedDate);
    assertTrue("the permission reached it, like every property it had not customised", storedDate.isAllowAttendeeToUpdate());
    assertEquals("and the open state it carried is clamped with it", Boolean.FALSE, storedDate.getOpen());
    assertFalse("so the member of the space who could answer a moment ago no longer can",
                agendaEventAttendeeService.canRespondToEvent(storedDate, spaceMemberNotInvited));
  }

  /** A link back to the event in eXo, of the shape NotificationUtils mints. */
  private static final String EVENT_LINK      = "http://localhost:8080/portal/dw/agenda?eventId=42";

  /** The video call, which is a different thing and has its own property. */
  private static final String CONFERENCE_LINK = "https://meet.example.com/room";


  @Test
  public void testCreateEvent() throws Exception { // NOSONAR
    try {
      Event event = new Event();
      event.setId(0);
      agendaEventService.createEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     0l);
      fail();
    } catch (IllegalArgumentException e) {
      // Expected
    }

    try {
      agendaEventService.createEvent(null,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(2);
      agendaEventService.createEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(0);
      agendaEventService.createEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setCalendarId(spaceCalendar.getId());
      agendaEventService.createEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      agendaEventService.createEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now().plusDays(1));
      event.setEnd(ZonedDateTime.now());
      agendaEventService.createEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      long userIdentityId = 2000l;
      agendaEventService.createEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     userIdentityId);
      fail();
    } catch (IllegalAccessException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      EventRecurrence recurrence = new EventRecurrence();
      event.setRecurrence(recurrence);
      agendaEventService.createEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      EventRecurrence recurrence = new EventRecurrence();
      event.setRecurrence(recurrence);
      recurrence.setFrequency(EventRecurrenceFrequency.DAILY);
      agendaEventService.createEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setCalendarId(12);
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      EventRecurrence recurrence = new EventRecurrence();
      event.setRecurrence(recurrence);
      recurrence.setFrequency(EventRecurrenceFrequency.DAILY);
      recurrence.setInterval(1);
      agendaEventService.createEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      EventRecurrence recurrence = new EventRecurrence();
      event.setRecurrence(recurrence);
      recurrence.setFrequency(EventRecurrenceFrequency.DAILY);
      recurrence.setInterval(1);
      agendaEventService.createEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser4Identity.getId()));
      fail();
    } catch (IllegalAccessException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      EventRecurrence recurrence = new EventRecurrence();
      event.setRecurrence(recurrence);
      recurrence.setFrequency(EventRecurrenceFrequency.DAILY);
      recurrence.setInterval(1);
      agendaEventService.createEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser2Identity.getId()));
    } catch (Exception e) {
      fail(e.getMessage());
    }

    try {
      spaceService.addRedactor(space, testuser1Identity.getRemoteId());

      Event event = new Event();
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      EventRecurrence recurrence = new EventRecurrence();
      event.setRecurrence(recurrence);
      recurrence.setFrequency(EventRecurrenceFrequency.DAILY);
      recurrence.setInterval(1);
      agendaEventService.createEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser2Identity.getId()));
      fail();
    } catch (IllegalAccessException e) {
      // expected
    }

    try {
      Event event = new Event();
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      EventRecurrence recurrence = new EventRecurrence();
      event.setRecurrence(recurrence);
      recurrence.setFrequency(EventRecurrenceFrequency.DAILY);
      recurrence.setInterval(1);
      agendaEventService.createEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
    } catch (AgendaException e) {
      fail(e.getMessage());
    }

    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;

    Event event = newEventInstance(start, start, allDay);
    LocalDate untilDate = event.getRecurrence().getUntil();
    Event createdEvent = createEvent(event.clone(),
                                     Long.parseLong(testuser1Identity.getId()),
                                     testuser2Identity,
                                     testuser3Identity);

    assertNotNull(createdEvent);
    assertTrue(createdEvent.getId() > 0);
    AgendaEventModification eventModification = eventCreationReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.ADDED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 1,
                 eventModification.getModificationTypes().size());

    assertEquals(event.getSummary(), createdEvent.getSummary());
    assertEquals(event.getDescription(), createdEvent.getDescription());
    assertEquals(event.getCalendarId(), createdEvent.getCalendarId());
    assertEquals(event.getColor(), createdEvent.getColor());
    assertEquals(event.getStart().toLocalDate(), createdEvent.getStart().toLocalDate());
    assertEquals(event.getEnd().toLocalDate(), createdEvent.getEnd().toLocalDate());
    assertEquals(event.getLocation(), createdEvent.getLocation());
    assertEquals(Long.parseLong(testuser1Identity.getId()), createdEvent.getCreatorId());
    assertEquals(event.getAvailability(), createdEvent.getAvailability());
    assertEquals(event.getOccurrence(), createdEvent.getOccurrence());
    assertNotNull(createdEvent.getAcl());
    assertTrue(createdEvent.getAcl().isCanEdit());
    assertFalse(createdEvent.getAcl().isAttendee());

    assertNotNull(createdEvent.getCreated());
    assertNull(createdEvent.getUpdated());
    assertEquals(event.getModifierId(), createdEvent.getModifierId());

    EventRecurrence createdEventRecurrence = createdEvent.getRecurrence();
    assertNotNull(createdEventRecurrence);
    assertTrue(createdEventRecurrence.getId() > 0);

    EventRecurrence eventRecurrence = event.getRecurrence();
    assertEquals(eventRecurrence.getFrequency(), createdEventRecurrence.getFrequency());
    assertEquals(eventRecurrence.getType(), createdEventRecurrence.getType());
    assertEquals(eventRecurrence.getInterval(), createdEventRecurrence.getInterval());
    assertTrue(createdEventRecurrence.getCount() == 0);
    assertNotNull(createdEventRecurrence.getUntil());
    assertEquals(untilDate,
                 createdEventRecurrence.getUntil());
    assertEquals(createdEvent.getRecurrence().getOverallEnd().toLocalDate(),
                 createdEventRecurrence.getUntil());
    assertEquals(eventRecurrence.getBySecond(), createdEventRecurrence.getBySecond());
    assertEquals(eventRecurrence.getByMinute(), createdEventRecurrence.getByMinute());
    assertEquals(eventRecurrence.getByHour(), createdEventRecurrence.getByHour());
    assertEquals(eventRecurrence.getByDay(), createdEventRecurrence.getByDay());
    assertEquals(eventRecurrence.getByMonthDay(), createdEventRecurrence.getByMonthDay());
    assertEquals(eventRecurrence.getByYearDay(), createdEventRecurrence.getByYearDay());
    assertEquals(eventRecurrence.getByMonth(), createdEventRecurrence.getByMonth());
    assertEquals(eventRecurrence.getByYearDay(), createdEventRecurrence.getByYearDay());

    assertNotNull(createdEventRecurrence.getOverallStart());
    assertEquals(start.toLocalDate(),
                 createdEventRecurrence.getOverallStart().toLocalDate());

    assertNotNull(createdEventRecurrence.getOverallEnd());
    assertEquals(start.plusDays(2).toLocalDate(),
                 createdEventRecurrence.getOverallEnd().toLocalDate());
  }

  @Test
  public void testCreateEvent_InSpace_AsMember() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;

    Event event = newEventInstance(start, start, allDay);
    event.setCalendarId(spaceCalendar.getId());
    Event createdEvent = createEvent(event.clone(),
                                     Long.parseLong(testuser1Identity.getId()),
                                     testuser2Identity,
                                     testuser3Identity);

    assertNotNull(createdEvent);
    assertTrue(createdEvent.getId() > 0);
    AgendaEventModification eventModification = eventCreationReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.ADDED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 1,
                 eventModification.getModificationTypes().size());

    try {
      event = newEventInstance(start, start, allDay);
      event.setCalendarId(spaceCalendar.getId());
      createEvent(event.clone(), Long.parseLong(testuser5Identity.getId()), testuser2Identity, testuser3Identity);
      fail("testuser5 is not member of space and shouldn't be able to create an event");
    } catch (IllegalAccessException e) {
      // Expected
    }
  }

  @Test
  public void testCreateEvent_InSpace_AsManager() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;
    spaceService.addRedactor(space, testuser1Identity.getRemoteId());
    spaceService.setManager(space, testuser2Identity.getRemoteId(), true);
    Event event = newEventInstance(start, start, allDay);
    event.setCalendarId(spaceCalendar.getId());
    Event createdEvent = createEvent(event.clone(),
                                     Long.parseLong(testuser2Identity.getId()),
                                     testuser3Identity);

    assertNotNull(createdEvent);
    assertTrue(createdEvent.getId() > 0);
    AgendaEventModification eventModification = eventCreationReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.ADDED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 1,
                 eventModification.getModificationTypes().size());
  }

  @Test
  public void testGetEventById() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;

    Event event = newEventInstance(start, start, allDay);
    event = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser2Identity);

    try {
      agendaEventService.getEventById(event.getId(), null, Long.parseLong(testuser3Identity.getId()));
      fail("Should fail when a non attendee attempts to access event");
    } catch (IllegalAccessException e) {
      // Expected
    }

    try {
      agendaEventService.getEventById(event.getId(), null, Long.parseLong(testuser3Identity.getId()));
      fail("Should fail when a non attendee attempts to access event");
    } catch (IllegalAccessException e) {
      // Expected
    }

    Event createdEvent = agendaEventService.getEventById(event.getId(), null, Long.parseLong(testuser2Identity.getId()));

    assertNotNull(createdEvent);
    assertTrue(createdEvent.getId() > 0);

    assertEquals(event.getSummary(), createdEvent.getSummary());
    assertEquals(event.getDescription(), createdEvent.getDescription());
    assertEquals(event.getCalendarId(), createdEvent.getCalendarId());
    assertEquals(event.getColor(), createdEvent.getColor());
    assertEquals(event.getLocation(), createdEvent.getLocation());
    assertEquals(event.getCreatorId(), createdEvent.getCreatorId());
    assertEquals(event.getAvailability(), createdEvent.getAvailability());
    assertEquals(event.getOccurrence(), createdEvent.getOccurrence());
    assertEquals(event.getStart().withZoneSameLocal(ZoneOffset.UTC), createdEvent.getStart().withZoneSameLocal(ZoneOffset.UTC));
    assertEquals(event.getEnd().withZoneSameLocal(ZoneOffset.UTC), createdEvent.getEnd().withZoneSameLocal(ZoneOffset.UTC));
    assertNotNull(createdEvent.getAcl());
    assertFalse(createdEvent.getAcl().isCanEdit());
    assertTrue(createdEvent.getAcl().isAttendee());

    assertNotNull(createdEvent.getCreated());
    assertNull(createdEvent.getUpdated());
    assertEquals(0, createdEvent.getModifierId());

    EventRecurrence createdEventRecurrence = createdEvent.getRecurrence();
    assertNotNull(createdEventRecurrence);
    assertTrue(createdEventRecurrence.getId() > 0);

    EventRecurrence eventRecurrence = event.getRecurrence();
    assertEquals(eventRecurrence.getFrequency(), createdEventRecurrence.getFrequency());
    assertEquals(eventRecurrence.getType(), createdEventRecurrence.getType());
    assertEquals(eventRecurrence.getInterval(), createdEventRecurrence.getInterval());
    assertTrue(createdEventRecurrence.getCount() == 0);
    assertEquals(start.plusDays(2).toLocalDate(),
                 createdEventRecurrence.getUntil());
    assertEquals(createdEvent.getRecurrence().getOverallEnd().toLocalDate(),
                 createdEventRecurrence.getUntil());
    assertEquals(eventRecurrence.getBySecond(), createdEventRecurrence.getBySecond());
    assertEquals(eventRecurrence.getByMinute(), createdEventRecurrence.getByMinute());
    assertEquals(eventRecurrence.getByHour(), createdEventRecurrence.getByHour());
    assertEquals(eventRecurrence.getByDay(), createdEventRecurrence.getByDay());
    assertEquals(eventRecurrence.getByMonthDay(), createdEventRecurrence.getByMonthDay());
    assertEquals(eventRecurrence.getByYearDay(), createdEventRecurrence.getByYearDay());
    assertEquals(eventRecurrence.getByMonth(), createdEventRecurrence.getByMonth());
    assertEquals(eventRecurrence.getByYearDay(), createdEventRecurrence.getByYearDay());

    assertNotNull(createdEventRecurrence.getOverallStart());
    assertEquals(start.toLocalDate(),
                 createdEventRecurrence.getOverallStart().toLocalDate());

    assertNotNull(createdEventRecurrence.getOverallEnd());
    assertEquals(start.plusDays(2).toLocalDate(),
                 createdEventRecurrence.getOverallEnd().toLocalDate());
  }

  @Test
  public void testGetEventById_Recurrent() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    ZonedDateTime end = getDate().withNano(0).plusHours(2);

    boolean allDay = false;

    Event event = newEventInstance(start, end, allDay);
    Event createdEvent = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser2Identity);
    createdEvent = agendaEventService.getEventById(createdEvent.getId(), null, Long.parseLong(testuser2Identity.getId()));

    assertNotNull(createdEvent);
    assertTrue(createdEvent.getId() > 0);

    assertEquals(event.getSummary(), createdEvent.getSummary());
    assertEquals(event.getDescription(), createdEvent.getDescription());
    assertEquals(event.getCalendarId(), createdEvent.getCalendarId());
    assertEquals(event.getColor(), createdEvent.getColor());
    assertEquals(event.getLocation(), createdEvent.getLocation());
    assertEquals(Long.parseLong(testuser1Identity.getId()), createdEvent.getCreatorId());
    assertEquals(event.getAvailability(), createdEvent.getAvailability());
    assertEquals(event.getOccurrence(), createdEvent.getOccurrence());
    assertEquals(event.getStart().withZoneSameInstant(ZoneOffset.UTC),
                 createdEvent.getStart().withZoneSameInstant(ZoneOffset.UTC));
    assertEquals(event.getEnd().withZoneSameInstant(ZoneOffset.UTC), createdEvent.getEnd().withZoneSameInstant(ZoneOffset.UTC));

    assertNotNull(createdEvent.getCreated());
    assertNull(createdEvent.getUpdated());
    assertEquals(0, createdEvent.getModifierId());

    EventRecurrence createdEventRecurrence = createdEvent.getRecurrence();
    assertNotNull(createdEventRecurrence);
    assertTrue(createdEventRecurrence.getId() > 0);

    EventRecurrence eventRecurrence = event.getRecurrence();
    assertEquals(eventRecurrence.getFrequency(), createdEventRecurrence.getFrequency());
    assertEquals(eventRecurrence.getType(), createdEventRecurrence.getType());
    assertEquals(eventRecurrence.getInterval(), createdEventRecurrence.getInterval());
    assertTrue(createdEventRecurrence.getCount() == 0);
    assertNotNull(createdEventRecurrence.getUntil());

    assertEquals(end.plusDays(2).toLocalDate(),
                 createdEventRecurrence.getUntil());
    assertEquals(createdEventRecurrence.getUntil(),
                 createdEvent.getRecurrence().getOverallEnd().withZoneSameInstant(ZoneOffset.UTC).toLocalDate());

    assertEquals(eventRecurrence.getBySecond(), createdEventRecurrence.getBySecond());
    assertEquals(eventRecurrence.getByMinute(), createdEventRecurrence.getByMinute());
    assertEquals(eventRecurrence.getByHour(), createdEventRecurrence.getByHour());
    assertEquals(eventRecurrence.getByDay(), createdEventRecurrence.getByDay());
    assertEquals(eventRecurrence.getByMonthDay(), createdEventRecurrence.getByMonthDay());
    assertEquals(eventRecurrence.getByYearDay(), createdEventRecurrence.getByYearDay());
    assertEquals(eventRecurrence.getByMonth(), createdEventRecurrence.getByMonth());
    assertEquals(eventRecurrence.getByYearDay(), createdEventRecurrence.getByYearDay());

    assertNotNull(createdEventRecurrence.getOverallStart());
    assertEquals(start.toLocalDate(),
                 createdEventRecurrence.getOverallStart().toLocalDate());

    assertNotNull(createdEventRecurrence.getOverallEnd());
    assertEquals(end.plusDays(2).toLocalDate(),
                 createdEventRecurrence.getOverallEnd().toLocalDate());
    assertEquals(end.plusDays(2).getHour(),
                 createdEventRecurrence.getOverallEnd().getHour());
    assertEquals(end.plusDays(2).getMinute(),
                 createdEventRecurrence.getOverallEnd().getMinute());
    assertEquals(end.plusDays(2).getSecond(),
                 createdEventRecurrence.getOverallEnd().getSecond());
  }

  @Test
  public void testGetEventById_RecurrenceAttributes() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;

    Event event = newEventInstance(start, start, allDay);
    event.getRecurrence().setType(EventRecurrenceType.YEARLY);
    event.getRecurrence().setFrequency(EventRecurrenceFrequency.YEARLY);
    event.getRecurrence().setBySecond(Collections.singletonList("1"));
    event.getRecurrence().setByMinute(Collections.singletonList("1"));
    event.getRecurrence().setByHour(Collections.singletonList("1"));
    event.getRecurrence().setByDay(Collections.singletonList("TU"));
    event.getRecurrence().setByMonthDay(Collections.singletonList("2"));
    event.getRecurrence().setByMonth(Collections.singletonList("3"));
    event.getRecurrence().setByWeekNo(Collections.singletonList("30"));
    event.getRecurrence().setByYearDay(Collections.singletonList("165"));
    event.getRecurrence().setBySetPos(Collections.singletonList("-1"));
    event = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser2Identity);

    Event createdEvent = agendaEventService.getEventById(event.getId(), null, Long.parseLong(testuser2Identity.getId()));

    assertNotNull(createdEvent);
    assertTrue(createdEvent.getId() > 0);

    EventRecurrence createdEventRecurrence = createdEvent.getRecurrence();
    assertNotNull(createdEventRecurrence);
    assertTrue(createdEventRecurrence.getId() > 0);

    EventRecurrence eventRecurrence = event.getRecurrence();
    assertTrue(createdEventRecurrence.getCount() == 0);
    assertEquals(eventRecurrence.getType(), createdEventRecurrence.getType());
    assertEquals(eventRecurrence.getFrequency(), createdEventRecurrence.getFrequency());
    assertEquals(eventRecurrence.getInterval(), createdEventRecurrence.getInterval());
    assertEquals(eventRecurrence.getBySecond(), createdEventRecurrence.getBySecond());
    assertEquals(eventRecurrence.getByMinute(), createdEventRecurrence.getByMinute());
    assertEquals(eventRecurrence.getByHour(), createdEventRecurrence.getByHour());
    assertEquals(eventRecurrence.getByDay(), createdEventRecurrence.getByDay());
    assertEquals(eventRecurrence.getByMonthDay(), createdEventRecurrence.getByMonthDay());
    assertEquals(eventRecurrence.getByYearDay(), createdEventRecurrence.getByYearDay());
    assertEquals(eventRecurrence.getByMonth(), createdEventRecurrence.getByMonth());
    assertEquals(eventRecurrence.getByYearDay(), createdEventRecurrence.getByYearDay());
  }

  @Test
  public void testGetEventById_Recurrent_AllDayEvent() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;

    Event event = newEventInstance(start, start, allDay);
    event = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser2Identity);

    try {
      agendaEventService.getEventById(event.getId(), null, Long.parseLong(testuser3Identity.getId()));
      fail("Should fail when a non attendee attempts to access event");
    } catch (IllegalAccessException e) {
      // Expected
    }

    Event createdEvent = agendaEventService.getEventById(event.getId(), null, Long.parseLong(testuser2Identity.getId()));

    assertNotNull(createdEvent);
    assertTrue(createdEvent.getId() > 0);

    assertEquals(event.getSummary(), createdEvent.getSummary());
    assertEquals(event.getDescription(), createdEvent.getDescription());
    assertEquals(event.getCalendarId(), createdEvent.getCalendarId());
    assertEquals(event.getColor(), createdEvent.getColor());
    assertEquals(event.getLocation(), createdEvent.getLocation());
    assertEquals(event.getCreatorId(), createdEvent.getCreatorId());
    assertEquals(event.getAvailability(), createdEvent.getAvailability());
    assertEquals(event.getOccurrence(), createdEvent.getOccurrence());
    assertEquals(event.getStart().withZoneSameLocal(ZoneOffset.UTC), createdEvent.getStart().withZoneSameLocal(ZoneOffset.UTC));
    assertEquals(event.getEnd().withZoneSameLocal(ZoneOffset.UTC), createdEvent.getEnd().withZoneSameLocal(ZoneOffset.UTC));
    assertEquals(event.getStart().toLocalDate(), createdEvent.getEnd().toLocalDate());

    assertNotNull(createdEvent.getCreated());
    assertNull(createdEvent.getUpdated());
    assertEquals(0, createdEvent.getModifierId());

    EventRecurrence createdEventRecurrence = createdEvent.getRecurrence();
    assertNotNull(createdEventRecurrence);
    assertTrue(createdEventRecurrence.getId() > 0);

    EventRecurrence eventRecurrence = event.getRecurrence();
    assertEquals(eventRecurrence.getFrequency(), createdEventRecurrence.getFrequency());
    assertEquals(eventRecurrence.getType(), createdEventRecurrence.getType());
    assertEquals(eventRecurrence.getInterval(), createdEventRecurrence.getInterval());
    assertTrue(createdEventRecurrence.getCount() == 0);
    assertEquals(start.plusDays(2).toLocalDate(),
                 createdEventRecurrence.getUntil());
    assertEquals(createdEvent.getRecurrence().getOverallEnd().toLocalDate(),
                 createdEventRecurrence.getUntil());
    assertEquals(eventRecurrence.getBySecond(), createdEventRecurrence.getBySecond());
    assertEquals(eventRecurrence.getByMinute(), createdEventRecurrence.getByMinute());
    assertEquals(eventRecurrence.getByHour(), createdEventRecurrence.getByHour());
    assertEquals(eventRecurrence.getByDay(), createdEventRecurrence.getByDay());
    assertEquals(eventRecurrence.getByMonthDay(), createdEventRecurrence.getByMonthDay());
    assertEquals(eventRecurrence.getByYearDay(), createdEventRecurrence.getByYearDay());
    assertEquals(eventRecurrence.getByMonth(), createdEventRecurrence.getByMonth());
    assertEquals(eventRecurrence.getByYearDay(), createdEventRecurrence.getByYearDay());

    assertNotNull(createdEventRecurrence.getOverallStart());
    assertEquals(start.toLocalDate(),
                 createdEventRecurrence.getOverallStart().toLocalDate());

    assertNotNull(createdEventRecurrence.getOverallEnd());
    assertEquals(start.plusDays(2).toLocalDate(),
                 createdEventRecurrence.getOverallEnd().toLocalDate());
  }

  @Test
  public void testCreateEventExceptionalOccurrence() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;

    Event event = newEventInstance(start, start, allDay);
    EventRecurrence recurrence = new EventRecurrence(0,
                                                     start.plusDays(2).toLocalDate(),
                                                     0,
                                                     EventRecurrenceType.DAILY,
                                                     EventRecurrenceFrequency.DAILY,
                                                     1,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null);
    event.setRecurrence(recurrence);

    event = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity);

    try {
      agendaEventService.createEventExceptionalOccurrence(5500l,
                                                          ATTENDEES,
                                                          CONFERENCES,
                                                          REMINDERS,
                                                          start.plusDays(2));
    } catch (AgendaException e) {
      // Expected, not existing id
    }

    try {
      agendaEventService.createEventExceptionalOccurrence(event.getId(),
                                                          ATTENDEES,
                                                          CONFERENCES,
                                                          REMINDERS,
                                                          start.plusDays(3));
    } catch (IllegalStateException e) {
      // Expected, not existing occurrence
    }

    try {
      agendaEventService.createEventExceptionalOccurrence(event.getId(),
                                                          ATTENDEES,
                                                          CONFERENCES,
                                                          REMINDERS,
                                                          start.minusDays(1));
    } catch (IllegalStateException e) {
      // Expected, not existing occurrence
    }

    ZonedDateTime occurrenceId = start.plusDays(1);
    Event exceptionalOccurrence = agendaEventService.createEventExceptionalOccurrence(event.getId(),
                                                                                      ATTENDEES,
                                                                                      CONFERENCES,
                                                                                      REMINDERS,
                                                                                      occurrenceId);

    assertNotNull(exceptionalOccurrence);
    assertNotNull(exceptionalOccurrence.getOccurrence());
    assertEquals(occurrenceId.withZoneSameInstant(ZoneOffset.UTC).toLocalDate(),
                 exceptionalOccurrence.getOccurrence().getId().withZoneSameInstant(ZoneOffset.UTC).toLocalDate());

    long eventId = exceptionalOccurrence.getId();
    assertTrue(eventId > 0);
    assertEquals(event.getId(), exceptionalOccurrence.getParentId());

    List<EventAttendee> eventAttendees = agendaEventAttendeeService.getEventAttendees(eventId).getEventAttendees();
    assertTrue(eventAttendees != null && !eventAttendees.isEmpty());

    List<EventConference> eventConferences = agendaEventConferenceService.getEventConferences(eventId);
    assertTrue(eventConferences != null && !eventConferences.isEmpty());

    long userIdentityId = Long.parseLong(testuser1Identity.getId());
    List<EventReminder> eventReminders = agendaEventReminderService.getEventReminders(eventId, userIdentityId);
    assertTrue(eventReminders != null && !eventReminders.isEmpty());
  }

  @Test
  public void testSaveEventExceptionalOccurrenceWithDST() throws Exception { // NOSONAR
    ZoneId dstTimeZone = ZoneId.of("Europe/Paris");
    ZonedDateTime start = ZonedDateTime.of(2021, 9, 15, 10, 0, 0, 0, dstTimeZone);
    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setTimeZoneId(dstTimeZone);
    EventRecurrence recurrence = new EventRecurrence(0,
                                                     null,
                                                     0,
                                                     EventRecurrenceType.WEEKLY,
                                                     EventRecurrenceFrequency.WEEKLY,
                                                     1,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null);
    event.setRecurrence(recurrence);

    event = createEvent(event, Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity);

    ZonedDateTime periodStart = ZonedDateTime.of(2021, 12, 3, 0, 0, 0, 0, dstTimeZone);
    List<Event> eventOccurrencesInPeriod = agendaEventService.getEventOccurrencesInPeriod(event, periodStart, periodStart.plusWeeks(1), dstTimeZone, 0);
    assertNotNull(eventOccurrencesInPeriod);
    assertEquals(1, eventOccurrencesInPeriod.size());
    Event occurrence = eventOccurrencesInPeriod.get(0);
    assertNotNull(occurrence);
    assertNotNull(occurrence.getOccurrence());

    Event exceptionalOccurrence = agendaEventService.saveEventExceptionalOccurrence(event.getId(), occurrence.getOccurrence().getId());
    ZonedDateTime exceptionalEventStart = exceptionalOccurrence.getStart().withZoneSameInstant(dstTimeZone);

    assertNotNull(exceptionalOccurrence);
    assertNotNull(exceptionalOccurrence.getOccurrence());
    assertEquals(LocalDate.of(2021, 12, 8),
                 exceptionalEventStart.toLocalDate());
    assertEquals(start.getHour(),
                 exceptionalEventStart.getHour());
    assertEquals(start.getMinute(),
                 exceptionalEventStart.getMinute());
  }

  @Test
  public void testBusyEventsAreOnlyAcceptedOnes() throws Exception { // NOSONAR
    // Backs the MCP free/busy primitive (get_availability / suggest_meeting_time / conflicts): a user is busy only for
    // events they ACCEPTED. An invited-but-not-yet-accepted event must NOT make them busy; accepting flips it to busy.
    ZonedDateTime start = getDate().withNano(0);
    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setRecurrence(null); // single (non-recurring) event
    event = createEvent(event.clone(),
                        Long.parseLong(testuser1Identity.getId()),
                        testuser1Identity,
                        testuser2Identity);

    long user2 = Long.parseLong(testuser2Identity.getId());
    EventFilter acceptedFilter = new EventFilter(user2,
                                                 null,
                                                 Collections.singletonList(EventAttendeeResponse.ACCEPTED),
                                                 start.minusHours(1),
                                                 start.plusHours(2),
                                                 10);
    // testuser2 was only invited -> NEEDS_ACTION -> not busy
    List<Event> before = agendaEventService.getEvents(acceptedFilter.clone(), ZoneOffset.UTC, user2);
    assertTrue("an invited-but-not-accepted event must NOT count as busy", before.isEmpty());

    // testuser2 accepts -> now busy
    agendaEventAttendeeService.sendEventResponse(event.getId(), user2, EventAttendeeResponse.ACCEPTED);
    List<Event> after = agendaEventService.getEvents(acceptedFilter.clone(), ZoneOffset.UTC, user2);
    assertEquals("an accepted event must count as busy", 1, after.size());
  }

  @Test
  public void testCancelSingleOccurrenceKeepsSurroundingOccurrences() throws Exception { // NOSONAR
    // Regression for EXO-88461: cancelling ONE occurrence of a recurring series must remove only that date and keep
    // every occurrence before AND after it (the MCP cancel_agenda_event(occurrence_id) bug used to drop this-and-future).
    ZoneId timeZone = ZoneOffset.UTC;
    ZonedDateTime start = ZonedDateTime.of(2022, 3, 7, 10, 0, 0, 0, timeZone);
    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setTimeZoneId(timeZone);
    // Weekly, 6 occurrences
    EventRecurrence recurrence = new EventRecurrence(0,
                                                     null,
                                                     6,
                                                     EventRecurrenceType.WEEKLY,
                                                     EventRecurrenceFrequency.WEEKLY,
                                                     1,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null);
    event.setRecurrence(recurrence);
    event = createEvent(event, Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity);

    ZonedDateTime periodStart = start.minusDays(1);
    ZonedDateTime periodEnd = start.plusWeeks(6).plusDays(1);
    List<Event> before = agendaEventService.getEventOccurrencesInPeriod(event, periodStart, periodEnd, timeZone, 0);
    assertEquals("expected 6 weekly occurrences before cancellation", 6, before.size());
    LocalDate secondDate = before.get(1).getStart().withZoneSameInstant(ZoneOffset.UTC).toLocalDate();
    LocalDate thirdDate = before.get(2).getStart().withZoneSameInstant(ZoneOffset.UTC).toLocalDate();
    LocalDate fourthDate = before.get(3).getStart().withZoneSameInstant(ZoneOffset.UTC).toLocalDate();

    // Cancel ONLY the 3rd occurrence exactly as the MCP tool does: materialize the exceptional occurrence, then
    // set its status to CANCELLED.
    Event exceptional = agendaEventService.saveEventExceptionalOccurrence(event.getId(),
                                                                          before.get(2).getOccurrence().getId());
    agendaEventService.updateEventFields(exceptional.getId(),
                                         Collections.singletonMap("status",
                                                                  Collections.singletonList(EventStatus.CANCELLED.name())),
                                         false,
                                         false,
                                         Long.parseLong(testuser1Identity.getId()));

    // The cancelled exceptional occurrence must be persisted as CANCELLED (so it is hidden from listings)
    assertEquals(EventStatus.CANCELLED, agendaEventService.getEventById(exceptional.getId()).getStatus());

    List<Event> after = agendaEventService.getEventOccurrencesInPeriod(event, periodStart, periodEnd, timeZone, 0);
    List<LocalDate> remainingDates = after.stream()
                                          .map(o -> o.getStart().withZoneSameInstant(ZoneOffset.UTC).toLocalDate())
                                          .toList();
    assertEquals("expected 5 occurrences after cancelling one", 5, after.size());
    assertFalse("cancelled 3rd occurrence must be gone", remainingDates.contains(thirdDate));
    // The occurrences surrounding the cancelled one (before AND after it) must still exist
    assertTrue("occurrence before the cancelled date must remain", remainingDates.contains(secondDate));
    assertTrue("occurrence after the cancelled date must remain", remainingDates.contains(fourthDate));
  }

  @Test
  public void testGetParentRecurrentEvents() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;

    Event event = newEventInstance(start, start, allDay);
    EventRecurrence recurrence = new EventRecurrence(0,
                                                     start.plusDays(2).toLocalDate(),
                                                     0,
                                                     EventRecurrenceType.DAILY,
                                                     EventRecurrenceFrequency.DAILY,
                                                     1,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null);
    event.setRecurrence(recurrence);

    event = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity);
    List<Event> parentRecurrentEvents = agendaEventService.getParentRecurrentEvents(start,
                                                                                    start.plusDays(2),
                                                                                    ZoneId.systemDefault());
    assertNotNull(parentRecurrentEvents);
    assertEquals(1, parentRecurrentEvents.size());

    Event exceptionalOccurrence = agendaEventService.createEventExceptionalOccurrence(event.getId(),
                                                                                      ATTENDEES,
                                                                                      CONFERENCES,
                                                                                      REMINDERS,
                                                                                      start.plusDays(1));

    assertNotNull(exceptionalOccurrence);
    parentRecurrentEvents = agendaEventService.getParentRecurrentEvents(start,
                                                                        start.plusDays(2),
                                                                        ZoneId.systemDefault());
    assertNotNull(parentRecurrentEvents);
    assertEquals(1, parentRecurrentEvents.size());
  }

  @Test
  public void testGetOccurrenceFromRecurrentEventByCount() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;

    Event event = newEventInstance(start, start, allDay);

    int count = 3;
    int interval = 1;
    LocalDate untilDate = start.plusDays(6).toLocalDate();
    EventRecurrence recurrence = new EventRecurrence(0,
                                                     untilDate,
                                                     count,
                                                     EventRecurrenceType.DAILY,
                                                     EventRecurrenceFrequency.DAILY,
                                                     interval,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null);
    event.setRecurrence(recurrence);

    event = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity);

    ZonedDateTime occurrenceDate = event.getStart().withZoneSameInstant(event.getTimeZoneId());
    Event eventOccurrence = agendaEventService.getEventOccurrence(event.getId(),
                                                                  occurrenceDate,
                                                                  event.getTimeZoneId(),
                                                                  Long.parseLong(testuser1Identity.getId()));
    assertNotNull(eventOccurrence);

    occurrenceDate = event.getStart().plusDays(interval).withZoneSameInstant(event.getTimeZoneId());
    eventOccurrence = agendaEventService.getEventOccurrence(event.getId(),
                                                            occurrenceDate,
                                                            event.getTimeZoneId(),
                                                            Long.parseLong(testuser1Identity.getId()));
    assertNotNull(eventOccurrence);

    occurrenceDate = event.getStart().plusDays(2).withZoneSameInstant(event.getTimeZoneId());
    eventOccurrence = agendaEventService.getEventOccurrence(event.getId(),
                                                            occurrenceDate,
                                                            event.getTimeZoneId(),
                                                            Long.parseLong(testuser1Identity.getId()));
    assertNotNull(eventOccurrence);

    occurrenceDate = event.getStart().plusDays(count).withZoneSameInstant(event.getTimeZoneId());
    eventOccurrence = agendaEventService.getEventOccurrence(event.getId(),
                                                            occurrenceDate,
                                                            event.getTimeZoneId(),
                                                            Long.parseLong(testuser1Identity.getId()));
    assertNull(eventOccurrence);

    occurrenceDate = event.getStart().plusDays(2).withZoneSameInstant(event.getTimeZoneId());
    eventOccurrence = agendaEventService.getEventOccurrence(event.getId(),
                                                            occurrenceDate,
                                                            event.getTimeZoneId(),
                                                            Long.parseLong(testuser1Identity.getId()));
    assertNotNull(eventOccurrence);
    assertNotNull(eventOccurrence.getOccurrence());
    assertNotNull(eventOccurrence.getOccurrence().getId());
    assertTrue(eventOccurrence.getId() == 0);
    assertEquals(occurrenceDate.toLocalDate(), eventOccurrence.getOccurrence().getId().toLocalDate());

    assertNotNull(eventOccurrence.getAcl());
    assertTrue(eventOccurrence.getAcl().isCanEdit());
    assertTrue(eventOccurrence.getAcl().isAttendee());
  }

  @Test
  public void testGetOccurrenceFromRecurrentEventByInterval() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;

    Event event = newEventInstance(start, start, allDay);

    int count = 0;
    int interval = 3;
    LocalDate untilDate = start.plusDays(interval * 2l).toLocalDate();
    EventRecurrence recurrence = new EventRecurrence(0,
                                                     untilDate,
                                                     count,
                                                     EventRecurrenceType.DAILY,
                                                     EventRecurrenceFrequency.DAILY,
                                                     interval,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null);
    event.setRecurrence(recurrence);

    event = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity);

    ZonedDateTime occurrenceDate = event.getStart().withZoneSameInstant(event.getTimeZoneId());
    Event eventOccurrence = agendaEventService.getEventOccurrence(event.getId(),
                                                                  occurrenceDate,
                                                                  event.getTimeZoneId(),
                                                                  Long.parseLong(testuser1Identity.getId()));
    assertNotNull(eventOccurrence);

    occurrenceDate = event.getStart().plusDays(interval).withZoneSameInstant(event.getTimeZoneId());
    eventOccurrence = agendaEventService.getEventOccurrence(event.getId(),
                                                            occurrenceDate,
                                                            event.getTimeZoneId(),
                                                            Long.parseLong(testuser1Identity.getId()));
    assertNotNull(eventOccurrence);

    occurrenceDate = event.getStart().plusDays(interval + 1l).withZoneSameInstant(event.getTimeZoneId());
    eventOccurrence = agendaEventService.getEventOccurrence(event.getId(),
                                                            occurrenceDate,
                                                            event.getTimeZoneId(),
                                                            Long.parseLong(testuser1Identity.getId()));
    assertNull(eventOccurrence);

    occurrenceDate = event.getStart().plusDays(interval * 2l).withZoneSameInstant(event.getTimeZoneId());
    eventOccurrence = agendaEventService.getEventOccurrence(event.getId(),
                                                            occurrenceDate,
                                                            event.getTimeZoneId(),
                                                            Long.parseLong(testuser1Identity.getId()));
    assertNotNull(eventOccurrence);
    assertNotNull(eventOccurrence.getOccurrence());
    assertNotNull(eventOccurrence.getOccurrence().getId());
    assertTrue(eventOccurrence.getId() == 0);
    assertEquals(occurrenceDate.toLocalDate(), eventOccurrence.getOccurrence().getId().toLocalDate());

    assertNotNull(eventOccurrence.getAcl());
    assertTrue(eventOccurrence.getAcl().isCanEdit());
    assertTrue(eventOccurrence.getAcl().isAttendee());
  }

  @Test
  public void testGetExceptionalOccurrenceEvent() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;

    Event event = newEventInstance(start, start, allDay);
    EventRecurrence recurrence = new EventRecurrence(0,
                                                     start.plusDays(2).toLocalDate(),
                                                     0,
                                                     EventRecurrenceType.DAILY,
                                                     EventRecurrenceFrequency.DAILY,
                                                     1,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null,
                                                     null);
    event.setRecurrence(recurrence);

    event = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity);
    long eventId = event.getId();

    List<Event> exceptionalOccurrenceEvents =
                                            agendaEventService.getExceptionalOccurrenceEvents(2000l,
                                                                                              null,
                                                                                              Long.parseLong(testuser1Identity.getId()));
    assertNotNull(exceptionalOccurrenceEvents);
    assertTrue(exceptionalOccurrenceEvents.isEmpty());

    try {
      agendaEventService.getExceptionalOccurrenceEvents(eventId,
                                                        null,
                                                        Long.parseLong(testuser3Identity.getId()));
      fail();
    } catch (IllegalAccessException e) {
      // Expected
    }

    Event exceptionalOccurrence = agendaEventService.createEventExceptionalOccurrence(eventId,
                                                                                      ATTENDEES,
                                                                                      CONFERENCES,
                                                                                      REMINDERS,
                                                                                      start.plusDays(1));

    assertNotNull(exceptionalOccurrence);
    assertTrue(exceptionalOccurrence.getId() > 0);
    assertNotNull(exceptionalOccurrence.getOccurrence());
    assertNotNull(exceptionalOccurrence.getOccurrence().getId());

    exceptionalOccurrenceEvents = agendaEventService.getExceptionalOccurrenceEvents(eventId,
                                                                                    null,
                                                                                    Long.parseLong(testuser1Identity.getId()));

    assertTrue(exceptionalOccurrenceEvents.stream()
                                          .anyMatch(exceptionalOccurrenceEvent -> exceptionalOccurrenceEvent.getId() == exceptionalOccurrence.getId()));

    Event eventOccurrence = agendaEventService.getEventOccurrence(exceptionalOccurrence.getParentId(),
                                                                  exceptionalOccurrence.getOccurrence().getId(),
                                                                  ZoneId.systemDefault(),
                                                                  Long.parseLong(testuser1Identity.getId()));
    assertNotNull(eventOccurrence);
    assertEquals(eventOccurrence.getId(), exceptionalOccurrence.getId());

    assertNotNull(eventOccurrence.getAcl());
    assertTrue(eventOccurrence.getAcl().isCanEdit());
    assertTrue(eventOccurrence.getAcl().isAttendee());
  }

  @Test
  public void testUpdateEvent() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = false;

    Event createdEvent = newEventInstance(start, start, allDay);
    createdEvent = createEvent(createdEvent.clone(), Long.parseLong(testuser1Identity.getId()), testuser2Identity);

    long eventId = createdEvent.getId();
    Event storedEvent = agendaEventService.getEventById(eventId, null, Long.parseLong(testuser2Identity.getId()));

    assertNotNull(storedEvent);
    assertTrue(storedEvent.getId() > 0);
    assertNotNull(storedEvent.getRecurrence());

    try {
      Event event = new Event();
      event.setParameters(createdEvent.getParameters());
      event.setId(eventId);
      agendaEventService.updateEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     0l);
      fail();
    } catch (IllegalArgumentException e) {
      // Expected
    }

    try {
      agendaEventService.updateEvent(null,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(0);
      agendaEventService.updateEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(eventId);
      agendaEventService.updateEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(eventId);
      event.setCalendarId(spaceCalendar.getId());
      agendaEventService.updateEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(eventId);
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      agendaEventService.updateEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(eventId);
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      event.setParentId(eventId);
      agendaEventService.updateEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(eventId);
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now().plusDays(1));
      event.setEnd(ZonedDateTime.now());
      agendaEventService.updateEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(eventId);
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      agendaEventService.updateEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     3000l);
      fail();
    } catch (IllegalAccessException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(eventId);
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      event.setRecurrence(new EventRecurrence());
      agendaEventService.updateEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     3000l);
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(eventId);
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      EventRecurrence recurrence = new EventRecurrence();
      event.setRecurrence(recurrence);
      recurrence.setFrequency(EventRecurrenceFrequency.DAILY);
      agendaEventService.updateEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(eventId);
      event.setCalendarId(1200);
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      EventRecurrence recurrence = new EventRecurrence();
      event.setRecurrence(recurrence);
      recurrence.setFrequency(EventRecurrenceFrequency.DAILY);
      recurrence.setInterval(1);
      agendaEventService.updateEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(eventId);
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      EventRecurrence recurrence = new EventRecurrence();
      event.setRecurrence(recurrence);
      recurrence.setFrequency(EventRecurrenceFrequency.DAILY);
      recurrence.setInterval(1);
      agendaEventService.updateEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser4Identity.getId()));
      fail();
    } catch (IllegalAccessException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(15000);
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      EventRecurrence recurrence = new EventRecurrence();
      event.setRecurrence(recurrence);
      recurrence.setFrequency(EventRecurrenceFrequency.DAILY);
      recurrence.setInterval(1);
      agendaEventService.updateEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      EventRecurrence recurrence = new EventRecurrence();
      event.setRecurrence(recurrence);
      recurrence.setFrequency(EventRecurrenceFrequency.DAILY);
      recurrence.setInterval(1);
      event = agendaEventService.createEvent(event,
                                             Collections.singletonList(new EventAttendee(0,
                                                                                         Long.parseLong(testuser2Identity.getId()),
                                                                                         EventAttendeeResponse.ACCEPTED)),
                                             Collections.emptyList(),
                                             Collections.emptyList(),
                                             null,
                                             null,
                                             true,
                                             Long.parseLong(testuser2Identity.getId()));
      agendaEventService.updateEvent(event,
                                     Collections.singletonList(new EventAttendee(0,
                                                                                 Long.parseLong(testuser2Identity.getId()),
                                                                                 EventAttendeeResponse.ACCEPTED)),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser2Identity.getId()));
    } catch (Exception e) {
      fail(e.getMessage());
    }

    try {
      spaceService.addRedactor(space, testuser1Identity.getRemoteId());

      Event event = new Event();
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      EventRecurrence recurrence = new EventRecurrence();
      event.setRecurrence(recurrence);
      recurrence.setFrequency(EventRecurrenceFrequency.DAILY);
      recurrence.setInterval(1);
      event = agendaEventService.createEvent(event,
                                             Collections.singletonList(new EventAttendee(0,
                                                                                         Long.parseLong(testuser2Identity.getId()),
                                                                                         EventAttendeeResponse.ACCEPTED)),
                                             Collections.emptyList(),
                                             Collections.emptyList(),
                                             null,
                                             null,
                                             true,
                                             Long.parseLong(testuser2Identity.getId()));
      agendaEventService.updateEvent(event,
                                     Collections.singletonList(new EventAttendee(0,
                                                                                 Long.parseLong(testuser2Identity.getId()),
                                                                                 EventAttendeeResponse.ACCEPTED)),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser2Identity.getId()));
      fail();
    } catch (IllegalAccessException e) {
      // Expected
    }

    try {
      Event event = new Event();
      event.setId(eventId);
      event.setCalendarId(spaceCalendar.getId());
      event.setStart(ZonedDateTime.now());
      event.setEnd(ZonedDateTime.now());
      EventRecurrence recurrence = new EventRecurrence();
      event.setRecurrence(recurrence);
      recurrence.setFrequency(EventRecurrenceFrequency.DAILY);
      recurrence.setInterval(1);
      agendaEventService.updateEvent(event,
                                     Collections.singletonList(new EventAttendee(0,
                                                                                 storedEvent.getCreatorId(),
                                                                                 EventAttendeeResponse.ACCEPTED)),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     Long.parseLong(testuser2Identity.getId()));
      fail();
    } catch (IllegalAccessException e) {
      // Expected
    }

    createdEvent = newEventInstance(start, start, allDay);
    createdEvent.setRecurrence(null);
    createdEvent = createEvent(createdEvent.clone(),
                               Long.parseLong(testuser1Identity.getId()),
                               testuser1Identity,
                               testuser2Identity);

    eventId = createdEvent.getId();

    List<EventReminder> reminders = agendaEventReminderService.getEventReminders(eventId,
                                                                                 Long.parseLong(testuser1Identity.getId()));
    assertNotNull(reminders);
    assertEquals(1, reminders.size());

    EventReminder eventReminder = reminders.get(0);
    assertNotNull(eventReminder);

    storedEvent = agendaEventService.getEventById(eventId, null, Long.parseLong(testuser2Identity.getId()));

    storedEvent.setRecurrence(null);

    agendaEventService.updateEvent(storedEvent,
                                   null,
                                   null,
                                   null,
                                   null,
                                   null,
                                   false,
                                   Long.parseLong(testuser1Identity.getId()));

    AgendaEventModification eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.REMINDER_DELETED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.CONFERENCE_DELETED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.ATTENDEE_DELETED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 4,
                 eventModification.getModificationTypes().size());

    Event updatedEvent = agendaEventService.getEventById(eventId, null, Long.parseLong(testuser1Identity.getId()));
    assertNotNull(updatedEvent);
    assertNull(updatedEvent.getRecurrence());
    assertNull(updatedEvent.getOccurrence());

    List<EventAttendee> eventAttendees = agendaEventAttendeeService.getEventAttendees(eventId).getEventAttendees();
    assertTrue(eventAttendees == null || eventAttendees.isEmpty());
    List<EventConference> eventConferences = agendaEventConferenceService.getEventConferences(eventId);
    assertTrue(eventConferences == null || eventConferences.isEmpty());

    updatedEvent.setAllowAttendeeToUpdate(true);
    updatedEvent.setAllowAttendeeToInvite(false);

    EventAttendee eventAttendeeTestUser2 = new EventAttendee(0,
                                                             updatedEvent.getId(),
                                                             Long.parseLong(testuser2Identity.getId()),
                                                             null);
    EventAttendee eventAttendeeTestUser1 = new EventAttendee(0,
                                                             updatedEvent.getId(),
                                                             Long.parseLong(testuser1Identity.getId()),
                                                             null);
    updatedEvent = agendaEventService.updateEvent(updatedEvent,
                                                  Arrays.asList(eventAttendeeTestUser1, eventAttendeeTestUser2),
                                                  null,
                                                  reminders,
                                                  null,
                                                  null,
                                                  false,
                                                  Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.REMINDER_ADDED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.ALLOW_MODIFY_UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.ATTENDEE_ADDED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 4,
                 eventModification.getModificationTypes().size());

    try {
      updatedEvent = agendaEventService.updateEvent(updatedEvent,
                                                    Arrays.asList(eventAttendeeTestUser1, eventAttendeeTestUser2),
                                                    null,
                                                    null,
                                                    null,
                                                    null,
                                                    false,
                                                    Long.parseLong(testuser3Identity.getId()));
      fail("shouldn't allow other attendee to update event");
    } catch (IllegalAccessException e) {
      // Expected
    }

    assertTrue(updatedEvent.isAllowAttendeeToUpdate());
    assertTrue("allowAttendeeToInvite should be true automatically when allowAttendeeToUpdate is set to true",
               updatedEvent.isAllowAttendeeToInvite());

    reminders = agendaEventReminderService.getEventReminders(eventId, Long.parseLong(testuser1Identity.getId()));
    assertNotNull(reminders);
    assertEquals(1, reminders.size());
    EventReminder sameEventReminder = reminders.get(0);
    assertNotNull(sameEventReminder);
    assertEquals(eventReminder.getDatetime(), sameEventReminder.getDatetime());

    updatedEvent.setAllowAttendeeToUpdate(false);
    updatedEvent.setStart(updatedEvent.getStart().plusDays(1));
    updatedEvent.setEnd(updatedEvent.getEnd().plusDays(1));
    updatedEvent = agendaEventService.updateEvent(updatedEvent,
                                                  Arrays.asList(eventAttendeeTestUser1, eventAttendeeTestUser2),
                                                  null,
                                                  null,
                                                  null,
                                                  null,
                                                  false,
                                                  Long.parseLong(testuser2Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.START_DATE_UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.END_DATE_UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.ALLOW_MODIFY_UPDATED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 4,
                 eventModification.getModificationTypes().size());

    assertTrue("Attendees shouldn't be able to modify allowAttendeeToInvite and allowAttendeeToUpdate",
               updatedEvent.isAllowAttendeeToUpdate());
    assertTrue(updatedEvent.isAllowAttendeeToInvite());

    reminders = agendaEventReminderService.getEventReminders(eventId, Long.parseLong(testuser1Identity.getId()));
    assertNotNull(reminders);
    assertEquals(1, reminders.size());
    sameEventReminder = reminders.get(0);
    assertNotNull(sameEventReminder);
    assertEquals(sameEventReminder.getDatetime(), eventReminder.getDatetime().plusDays(1));
  }

  @Test
  public void testUpdateEventFields() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;

    Event createdEvent = newEventInstance(start, start, allDay);
    createdEvent = createEvent(createdEvent.clone(), Long.parseLong(testuser1Identity.getId()), testuser2Identity);

    long eventId = createdEvent.getId();
    Event storedEvent = agendaEventService.getEventById(eventId, null, Long.parseLong(testuser2Identity.getId()));

    assertNotNull(storedEvent);
    assertTrue(storedEvent.getId() > 0);
    assertNotNull(storedEvent.getRecurrence());

    try {
      Event event = new Event();
      event.setId(eventId);
      agendaEventService.updateEvent(event,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     true,
                                     0l);
      fail();
    } catch (IllegalArgumentException e) {
      // Expected
    }

    Map<String, List<String>> fields = getFields("summary", "fieldValue");
    try {
      agendaEventService.updateEventFields(0,
                                           fields,
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           fields,
                                           true,
                                           true,
                                           0l);
      fail();
    } catch (IllegalArgumentException e) {
      // Expected
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           fields,
                                           true,
                                           true,
                                           2000l);
      fail();
    } catch (IllegalAccessException e) {
      // Expected
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           fields,
                                           true,
                                           true,
                                           Long.parseLong(testuser5Identity.getId()));
      fail();
    } catch (IllegalAccessException e) {
      // Expected
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("calendarId", "-1"),
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("calendarId", "500000"),
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("timeZoneId", ""),
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("timeZoneId", "Not existant"),
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (Exception e) {
      // Expected
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("start", ""),
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("end", ""),
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("start", "2080-10-10"),
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("end", "2010-10-10"),
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (AgendaException e) {
      // Expected
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("recurrence", ""),
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected: an unsupported field is a caller error (400), was 500
      assertEquals("agenda.eventFieldNotSupported", e.getMessage());
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("id", "2553"),
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected: an unsupported field is a caller error (400), was 500
      assertEquals("agenda.eventFieldNotSupported", e.getMessage());
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("parentId", "2553"),
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected: an unsupported field is a caller error (400), was 500
      assertEquals("agenda.eventFieldNotSupported", e.getMessage());
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("created", "2020-10-10"),
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected: an unsupported field is a caller error (400), was 500
      assertEquals("agenda.eventFieldNotSupported", e.getMessage());
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("occurrence", "2020-10-10"),
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected: an unsupported field is a caller error (400), was 500
      assertEquals("agenda.eventFieldNotSupported", e.getMessage());
    }

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("acl", ""),
                                           true,
                                           true,
                                           Long.parseLong(testuser1Identity.getId()));
      fail();
    } catch (IllegalArgumentException e) {
      // Expected: an unsupported field is a caller error (400), was 500
      assertEquals("agenda.eventFieldNotSupported", e.getMessage());
    }

    createdEvent = newEventInstance(start, start, allDay);
    createdEvent = createEvent(createdEvent.clone(),
                               Long.parseLong(testuser1Identity.getId()),
                               testuser1Identity,
                               testuser2Identity,
                               testuser3Identity);
    eventId = createdEvent.getId();

    List<EventReminder> reminders = agendaEventReminderService.getEventReminders(eventId,
                                                                                 Long.parseLong(testuser1Identity.getId()));
    assertNotNull(reminders);
    assertEquals(1, reminders.size());

    EventReminder eventReminder = reminders.get(0);
    assertNotNull(eventReminder);

    String fieldName = "calendarId";
    String fieldValue = String.valueOf(spaceCalendar.getId());
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    AgendaEventModification eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.OWNER_UPDATED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 2,
                 eventModification.getModificationTypes().size());

    Event event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, String.valueOf(event.getCalendarId()));

    fieldName = "summary";
    fieldValue = "summaryValue";
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.SUMMARY_UPDATED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 2,
                 eventModification.getModificationTypes().size());

    event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, String.valueOf(event.getSummary()));

    fieldName = "description";
    fieldValue = "descriptionValue";
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.DESCRIPTION_UPDATED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 2,
                 eventModification.getModificationTypes().size());

    event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, String.valueOf(event.getDescription()));

    fieldName = "location";
    fieldValue = "locationValue";
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.LOCATION_UPDATED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 2,
                 eventModification.getModificationTypes().size());

    event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, String.valueOf(event.getLocation()));

    fieldName = "color";
    fieldValue = "colorValue";
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.COLOR_UPDATED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 2,
                 eventModification.getModificationTypes().size());

    event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, String.valueOf(event.getColor()));

    fieldName = "timeZoneId";
    fieldValue = "Europe/Paris";
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.TIMEZONE_UPDATED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 2,
                 eventModification.getModificationTypes().size());

    event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, event.getTimeZoneId().getId());

    reminders = agendaEventReminderService.getEventReminders(eventId, Long.parseLong(testuser1Identity.getId()));
    assertNotNull(reminders);
    assertEquals(1, reminders.size());
    EventReminder sameEventReminder = reminders.get(0);
    assertNotNull(sameEventReminder);
    assertEquals(sameEventReminder.getDatetime(), eventReminder.getDatetime());

    fieldName = "start";
    fieldValue = AgendaDateUtils.toRFC3339Date(start.minusDays(1), ZoneId.systemDefault(), allDay);
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.START_DATE_UPDATED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 2,
                 eventModification.getModificationTypes().size());

    event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, AgendaDateUtils.toRFC3339Date(event.getStart(), ZoneId.systemDefault(), allDay));

    reminders = agendaEventReminderService.getEventReminders(eventId, Long.parseLong(testuser1Identity.getId()));
    assertNotNull(reminders);
    assertEquals(1, reminders.size());

    EventReminder updatedEventReminder = reminders.get(0);
    assertNotNull(updatedEventReminder);
    assertNotEquals(updatedEventReminder.getDatetime(), eventReminder.getDatetime());

    fieldName = "end";
    fieldValue = AgendaDateUtils.toRFC3339Date(start.plusDays(2), ZoneId.systemDefault(), allDay);
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.END_DATE_UPDATED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 2,
                 eventModification.getModificationTypes().size());

    event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, AgendaDateUtils.toRFC3339Date(event.getEnd(), ZoneId.systemDefault(), allDay));

    fieldName = "allDay";
    fieldValue = String.valueOf(!allDay);
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.START_DATE_UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.END_DATE_UPDATED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 3,
                 eventModification.getModificationTypes().size());

    event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, String.valueOf(event.isAllDay()));

    fieldName = "availability";
    fieldValue = EventAvailability.BUSY.name();
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.AVAILABILITY_UPDATED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 2,
                 eventModification.getModificationTypes().size());

    event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, event.getAvailability().name());

    // EXO-90322: the same walk for the visibility, because this is the one path
    // that can un-mask a private event — a blank value resets it to DEFAULT —
    // and because the modification set is what decides whether a connector
    // rewrites every attendee's synchronised copy
    fieldName = "visibility";
    fieldValue = EventVisibility.PRIVATE.name();
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.VISIBILITY_UPDATED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 2,
                 eventModification.getModificationTypes().size());

    event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, event.getVisibility().name());

    fieldValue = "";
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    event = agendaEventService.getEventById(eventId);
    assertEquals("a blank value resets the visibility to DEFAULT, which publishes in full",
                 EventVisibility.DEFAULT,
                 event.getVisibility());

    fieldName = "status";
    fieldValue = EventStatus.TENTATIVE.name();
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.STATUS_UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.SWITCHED_EVENT_TO_DATE_POLL));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 3,
                 eventModification.getModificationTypes().size());

    event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, event.getStatus().name());

    fieldName = "status";
    fieldValue = EventStatus.CONFIRMED.name();
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.STATUS_UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.SWITCHED_DATE_POLL_TO_EVENT));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 3,
                 eventModification.getModificationTypes().size());

    event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, event.getStatus().name());

    fieldName = "allowAttendeeToUpdate";
    fieldValue = String.valueOf(!event.isAllowAttendeeToUpdate());
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.ALLOW_MODIFY_UPDATED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 2,
                 eventModification.getModificationTypes().size());

    event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, String.valueOf(event.isAllowAttendeeToUpdate()));

    fieldName = "allowAttendeeToInvite";
    fieldValue = String.valueOf(!event.isAllowAttendeeToInvite());
    agendaEventService.updateEventFields(eventId,
                                         getFields(fieldName, fieldValue),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    eventModification = eventUpdateReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.UPDATED));
    assertTrue(eventModification.hasModification(AgendaEventModificationType.ALLOW_INVITE_UPDATED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 2,
                 eventModification.getModificationTypes().size());

    event = agendaEventService.getEventById(eventId);
    assertEquals(fieldValue, String.valueOf(event.isAllowAttendeeToInvite()));
  }

  /**
   * An update that does not state the visibility or the availability keeps the
   * stored ones, and an update that states them stores what it states. The
   * caller shape is caldav-integration's inbound sync, whose
   * IcsEventMapper.toEvent builds a fresh Event with no visibility before
   * calling updateEvent: a PRIVATE event must stay masked on the calendar-link
   * feed after it. An explicit reset stays updateEventFields' blank value,
   * pinned in testUpdateEventFields. The stated branch is the form's own save
   * path (a full PUT through updateEvent), so a guard that always kept the stored
   * value would make the visibility and availability selects no-ops.
   *
   * @throws Exception when the update fails
   */
  @Test
  public void testUpdateEventWithoutVisibilityKeepsTheStoredOne() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    Event createdEvent = newEventInstance(start, start, false);
    createdEvent = createEvent(createdEvent.clone(), Long.parseLong(testuser1Identity.getId()), testuser2Identity);
    long eventId = createdEvent.getId();
    agendaEventService.updateEventFields(eventId,
                                         getFields("visibility", EventVisibility.PRIVATE.name()),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));
    agendaEventService.updateEventFields(eventId,
                                         getFields("availability", EventAvailability.FREE.name()),
                                         true,
                                         true,
                                         Long.parseLong(testuser1Identity.getId()));

    Event event = agendaEventService.getEventById(eventId, null, Long.parseLong(testuser1Identity.getId()));
    event.setVisibility(null);
    event.setAvailability(null);
    agendaEventService.updateEvent(event,
                                   null,
                                   null,
                                   null,
                                   null,
                                   null,
                                   false,
                                   Long.parseLong(testuser1Identity.getId()));

    Event stored = agendaEventService.getEventById(eventId);
    assertEquals("an update that states no visibility must not un-mask a private event",
                 EventVisibility.PRIVATE,
                 stored.getVisibility());
    assertEquals("an update that states no availability must not turn a free event busy",
                 EventAvailability.FREE,
                 stored.getAvailability());

    event = agendaEventService.getEventById(eventId, null, Long.parseLong(testuser1Identity.getId()));
    event.setVisibility(EventVisibility.PUBLIC);
    event.setAvailability(EventAvailability.BUSY);
    agendaEventService.updateEvent(event,
                                   null,
                                   null,
                                   null,
                                   null,
                                   null,
                                   false,
                                   Long.parseLong(testuser1Identity.getId()));

    stored = agendaEventService.getEventById(eventId);
    assertEquals("a stated visibility is stored", EventVisibility.PUBLIC, stored.getVisibility());
    assertEquals("a stated availability is stored", EventAvailability.BUSY, stored.getAvailability());
  }

  /**
   * An event is created without a capacity limit, and a save that states
   * neither the capacity nor its reached marker keeps the stored ones:
   * {@code updateEvent} rebuilds the row it writes positionally, and the
   * capacity is not part of that constructor, so without its explicit copy
   * any edit of the title would remove the limit; the marker is not written
   * by a save of the row at all. The caller shape is caldav-integration's
   * inbound sync, which builds a fresh Event.
   * <p>
   * The event is open in a space's calendar, the only event a save keeps a
   * limit on; the limit is seeded through the storage, with its marker.
   * <p>
   * Mutation note: with the capacity copy line removed from
   * {@code updateEvent}, the limit assertion after the save fails.
   *
   * @throws Exception when the save fails
   */
  @Test
  public void testUpdateEventWithoutCapacityKeepsTheStoredOneAndItsReachedMarker() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorIdentityId = Long.parseLong(testuser1Identity.getId());
    Event openEvent = newEventInstance(start, start, false);
    openEvent.setCalendarId(spaceCalendar.getId());
    openEvent.setOpen(true);
    Event createdEvent = createEvent(openEvent, creatorIdentityId, testuser2Identity);
    long eventId = createdEvent.getId();

    Event created = agendaEventService.getEventById(eventId);
    assertEquals("an event is created without a limit", Integer.valueOf(0), created.getCapacity());
    assertNull("and without a reached marker", created.getCapacityReachedDate());

    ZonedDateTime reached = ZonedDateTime.now(ZoneOffset.UTC).withNano(0);
    Event seeded = agendaEventStorage.getEventById(eventId);
    seeded.setCapacity(12);
    agendaEventStorage.updateEvent(seeded);
    saveCapacityReachedDate(eventId, reached);

    Event event = agendaEventService.getEventById(eventId, null, creatorIdentityId);
    event.setSummary("Renamed");
    event.setCapacity(null);
    event.setCapacityReachedDate(null);
    agendaEventService.updateEvent(event, null, null, null, null, null, false, creatorIdentityId);

    Event stored = agendaEventService.getEventById(eventId);
    assertEquals("the save is applied", "Renamed", stored.getSummary());
    assertEquals("a save that states no capacity keeps the stored limit", Integer.valueOf(12), stored.getCapacity());
    assertNotNull("and the reached marker", stored.getCapacityReachedDate());
    assertEquals(reached.toInstant(), stored.getCapacityReachedDate().toInstant());
  }

  /**
   * A date materialised from its series is cloned from it: it carries the
   * series' limit, as its own pool from then on, but not the series' reached
   * marker, which another date of the series may have set.
   * <p>
   * Mutation note: with the marker reset removed from
   * {@code createEventExceptionalOccurrence}, the new row carries the series'
   * marker and the last assertion fails.
   *
   * @throws Exception when a write fails
   */
  @Test
  public void testExceptionalOccurrenceCarriesTheSeriesCapacityButNotItsReachedMarker() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorIdentityId = Long.parseLong(testuser1Identity.getId());
    Event series = newEventInstance(start, start, false);
    series.setCalendarId(spaceCalendar.getId());
    long seriesId = createEvent(series, creatorIdentityId, testuser2Identity).getId();

    Event seeded = agendaEventStorage.getEventById(seriesId);
    seeded.setCapacity(12);
    agendaEventStorage.updateEvent(seeded);
    saveCapacityReachedDate(seriesId, ZonedDateTime.now(ZoneOffset.UTC).withNano(0));
    assertNotNull("the series is marked", agendaEventService.getEventById(seriesId).getCapacityReachedDate());

    Event occurrence = agendaEventService.createEventExceptionalOccurrence(seriesId, null, null, null, start.plusDays(1));

    Event stored = agendaEventService.getEventById(occurrence.getId());
    assertEquals("the date carries its series' limit", Integer.valueOf(12), stored.getCapacity());
    assertNull("but not its series' reached marker", stored.getCapacityReachedDate());
  }

  @Test
  public void testUpdateEvent_InSpace_AsMember() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;

    Event event = newEventInstance(start, start, allDay);
    event.setCalendarId(spaceCalendar.getId());
    event.setAllowAttendeeToUpdate(true);
    Event createdEvent = createEvent(event.clone(),
                                     Long.parseLong(testuser1Identity.getId()),
                                     testuser2Identity,
                                     testuser3Identity);

    assertNotNull(createdEvent);
    assertTrue(createdEvent.getId() > 0);

    String newDescription = "Desc2";
    createdEvent.setDescription(newDescription);
    agendaEventService.updateEvent(createdEvent,
                                   null,
                                   null,
                                   null,
                                   null,
                                   null,
                                   false,
                                   Long.parseLong(testuser2Identity.getId()));

    Event updatedEvent = agendaEventService.getEventById(createdEvent.getId(), null, Long.parseLong(testuser2Identity.getId()));

    assertNotNull(updatedEvent);
    assertEquals(newDescription, updatedEvent.getDescription());

    spaceService.removeMember(space, testuser2Identity.getRemoteId());
    try {
      agendaEventService.updateEvent(updatedEvent,
                                     null,
                                     null,
                                     null,
                                     null,
                                     null,
                                     false,
                                     Long.parseLong(testuser2Identity.getId()));
      fail("testuser2 shouldn't be able to update a previously created event by him, while he's not member of space anymore");
    } catch (IllegalAccessException e) {
      // Expected
    }
  }

  @Test
  public void testDeleteEvent() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;

    Event event = newEventInstance(start, start, allDay);
    event = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser2Identity);

    long eventId = event.getId();
    try {
      agendaEventService.deleteEventById(eventId, Long.parseLong(testuser2Identity.getId()));
      fail("Event with id " + eventId + " shouldn't be deletable by an attendee");
    } catch (IllegalAccessException e) {
      // Expected to have this exception, just check if event really always
      // exists
      event = agendaEventService.getEventById(eventId, null, Long.parseLong(testuser1Identity.getId()));
      assertNotNull(event);
    }

    RequestLifeCycle.restartTransaction();
    agendaEventService.deleteEventById(eventId, Long.parseLong(testuser1Identity.getId()));
    AgendaEventModification eventModification = eventDeletionReference.get();
    assertNotNull(eventModification);
    assertTrue(eventModification.hasModification(AgendaEventModificationType.DELETED));
    assertEquals("Modification types are more than expected : " + eventModification.getModificationTypes(),
                 1,
                 eventModification.getModificationTypes().size());
    // The row is gone: the change carries the event it deleted (EXO-98132).
    // Mutant: the former event not set
    assertNotNull(eventModification.getFormerEvent());
    assertEquals(eventId, eventModification.getFormerEvent().getId());
    assertEquals(event.getSummary(), eventModification.getFormerEvent().getSummary());

    event = agendaEventService.getEventById(eventId, null, Long.parseLong(testuser1Identity.getId()));
    assertNull(event);

    List<EventAttendee> eventAttendees = agendaEventAttendeeService.getEventAttendees(eventId).getEventAttendees();
    assertTrue(eventAttendees == null || eventAttendees.isEmpty());
    List<EventConference> eventConferences = agendaEventConferenceService.getEventConferences(eventId);
    assertTrue(eventConferences == null || eventConferences.isEmpty());
  }

  @Test
  public void testGetEvents_Recurrent_WithExceptionalEvent() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    ZonedDateTime end = getDate().plusHours(2).withNano(0);

    boolean allDay = false;

    Event event = newEventInstance(start, end, allDay);
    event = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser2Identity);
    Event createdEvent = agendaEventService.getEventById(event.getId(),
                                                         ZoneId.systemDefault(),
                                                         Long.parseLong(testuser2Identity.getId()));

    assertNotNull(createdEvent);
    assertTrue(createdEvent.getId() > 0);
    EventFilter eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                              null,
                                              null,
                                              getDate().plusHours(1),
                                              getDate().plusMinutes(90),
                                              0);
    List<Event> events = agendaEventService.getEvents(eventFilter,
                                                      ZoneId.systemDefault(),
                                                      Long.parseLong(testuser2Identity.getId()));

    assertNotNull(events);
    assertEquals(1, events.size());
    assertEquals(0, events.get(0).getId());

    Event exceptionalEvent = events.get(0).clone();
    exceptionalEvent = createEvent(exceptionalEvent, Long.parseLong(testuser1Identity.getId()), testuser2Identity);

    eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                  null,
                                  null,
                                  getDate().plusHours(1),
                                  getDate().plusMinutes(90),
                                  0);
    events = agendaEventService.getEvents(eventFilter, ZoneId.systemDefault(), Long.parseLong(testuser2Identity.getId()));

    assertNotNull(events);
    assertEquals(1, events.size());
    assertTrue(events.get(0).getId() > 0);
    assertEquals(exceptionalEvent.getId(), events.get(0).getId());

    eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                  null,
                                  null,
                                  getDate().plusHours(1).plusDays(1),
                                  getDate().plusMinutes(90).plusDays(1),
                                  0);
    events = agendaEventService.getEvents(eventFilter, ZoneId.systemDefault(), Long.parseLong(testuser2Identity.getId()));

    assertNotNull(events);
    assertEquals(1, events.size());
    assertEquals(0, events.get(0).getId());

    exceptionalEvent.setEnd(exceptionalEvent.getEnd().plusDays(1));
    exceptionalEvent.setStart(exceptionalEvent.getStart().plusDays(1));
    agendaEventService.updateEvent(exceptionalEvent,
                                   ATTENDEES,
                                   null,
                                   null,
                                   null,
                                   null,
                                   false,
                                   Long.parseLong(testuser1Identity.getId()));

    eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                  null,
                                  null,
                                  getDate().plusHours(1),
                                  getDate().plusMinutes(90),
                                  0);
    events = agendaEventService.getEvents(eventFilter, ZoneId.systemDefault(), Long.parseLong(testuser2Identity.getId()));
    assertNotNull(events);
    assertEquals(0, events.size());

    eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                  null,
                                  null,
                                  getDate().plusHours(1).plusDays(1),
                                  getDate().plusMinutes(90).plusDays(1),
                                  0);
    events = agendaEventService.getEvents(eventFilter, ZoneId.systemDefault(), Long.parseLong(testuser2Identity.getId()));
    assertNotNull(events);
    assertEquals(2, events.size());
    assertTrue(events.stream().noneMatch(occurrenceEvent -> occurrenceEvent.getOccurrence() == null));
    assertTrue(events.stream().anyMatch(occurrenceEvent -> occurrenceEvent.getOccurrence().isExceptional()));
    assertTrue(events.stream().anyMatch(occurrenceEvent -> !occurrenceEvent.getOccurrence().isExceptional()));
  }

  @Test
  public void testGetEvents_SpaceMembers() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);

    boolean allDay = true;

    Identity spaceIdentity = identityManager.getOrCreateIdentity(SpaceIdentityProvider.NAME, space.getPrettyName());

    Event event = newEventInstance(start, start, allDay);
    event = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), spaceIdentity);
    Event createdEvent = agendaEventService.getEventById(event.getId(),
                                                         null,
                                                         Long.parseLong(testuser2Identity.getId()));

    assertNotNull(createdEvent);
    assertTrue(createdEvent.getId() > 0);

    try {
      agendaEventService.getEventById(event.getId(),
                                      null,
                                      Long.parseLong(testuser4Identity.getId()));
      fail("Should throw an exception when a non member user attempts to access a space event");
    } catch (IllegalAccessException e) {
      // Expected
    }

    EventFilter eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                              null,
                                              null,
                                              getDate().plusHours(1),
                                              getDate().plusMinutes(90),
                                              0);
    List<Event> events = agendaEventService.getEvents(eventFilter,
                                                      ZoneId.systemDefault(),
                                                      Long.parseLong(testuser2Identity.getId()));
    assertNotNull(events);
    assertEquals(1, events.size());

    eventFilter = new EventFilter(Long.parseLong(testuser4Identity.getId()),
                                  null,
                                  null,
                                  getDate().plusHours(1),
                                  getDate().plusMinutes(90),
                                  0);
    events = agendaEventService.getEvents(eventFilter, ZoneId.systemDefault(), Long.parseLong(testuser4Identity.getId()));
    assertNotNull(events);
    assertEquals(0, events.size());
  }

  @Test
  public void testGetEvents() throws Exception { // NOSONAR
    ZonedDateTime date = getDate();

    ZonedDateTime start = date.withNano(0);
    ZonedDateTime end = start.plusHours(2);

    Event event = newEventInstance(start, end, false);
    Event event1 = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser2Identity, testuser3Identity);
    event1 = agendaEventService.getEventById(event1.getId(),
                                             null,
                                             Long.parseLong(testuser1Identity.getId()));
    assertNotNull(event1);

    EventFilter eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                              null,
                                              null,
                                              start,
                                              end,
                                              0);
    List<Event> events = agendaEventService.getEvents(eventFilter,
                                                      ZoneId.systemDefault(),
                                                      Long.parseLong(testuser2Identity.getId()));
    assertNotNull(events);
    assertEquals(1, events.size());

    Event occurrenceEvent = events.get(0);
    assertEquals(0, occurrenceEvent.getId());
    assertEquals(event1.getId(), occurrenceEvent.getParentId());

    eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                  null,
                                  null,
                                  date.plusHours(1),
                                  date.plusMinutes(90),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser2Identity.getId()));
    assertNotNull(events);
    assertEquals(1, events.size());

    assertEquals(0, occurrenceEvent.getId());
    assertEquals(event1.getId(), occurrenceEvent.getParentId());

    event = newEventInstance(start, start, true);
    createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser2Identity);

    eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                  null,
                                  null,
                                  date.plusHours(1),
                                  date.plusMinutes(90),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser2Identity.getId()));
    assertNotNull(events);
    assertEquals(2, events.size());

    eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                  null,
                                  null,
                                  date.plusHours(1),
                                  date.plusMinutes(90).plusDays(1),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser2Identity.getId()));
    assertNotNull(events);
    assertEquals(4, events.size());

    eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                  null,
                                  null,
                                  event1.getRecurrence()
                                        .getUntil()
                                        .plusDays(2)
                                        .atStartOfDay(ZoneId.systemDefault()),
                                  event1.getRecurrence()
                                        .getUntil()
                                        .plusDays(4)
                                        .atStartOfDay(ZoneId.systemDefault())
                                        .minusSeconds(1),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser2Identity.getId()));
    assertNotNull(events);
    assertEquals(0, events.size());

    event = newEventInstance(start, end, false);
    event.setCalendarId(spaceCalendar.getId());
    createEvent(event, Long.parseLong(testuser1Identity.getId()), testuser2Identity, testuser3Identity);

    eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                  null,
                                  null,
                                  date.plusHours(1),
                                  date.plusMinutes(90).plusDays(1),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser2Identity.getId()));
    assertNotNull(events);
    assertEquals(6, events.size());

    spaceService.deleteSpace(space);

    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser2Identity.getId()));
    assertNotNull(events);
    assertEquals(4, events.size());
  }

  @Test
  public void testGetEventsByOwner() throws Exception { // NOSONAR
    ZonedDateTime date = getDate();

    ZonedDateTime start = date.withNano(0);
    ZonedDateTime end = start.plusHours(2);

    long testuser1Id = Long.parseLong(testuser1Identity.getId());
    try {
      EventFilter eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                                Collections.singletonList(testuser1Id),
                                                null,
                                                date.plusHours(1),
                                                date.plusMinutes(90),
                                                0);
      agendaEventService.getEvents(eventFilter,
                                   ZoneId.systemDefault(),
                                   Long.parseLong(testuser2Identity.getId()));
      fail("User 'testuser2' shouldn't be able to access calendar of user 'testuser1'");
    } catch (IllegalAccessException e) {
      // Expected
    }

    Event event = newEventInstance(start, end, false);
    Event event1 = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity);
    event1 = agendaEventService.getEventById(event1.getId(),
                                             null,
                                             Long.parseLong(testuser1Identity.getId()));

    EventFilter eventFilter = new EventFilter(Long.parseLong(testuser1Identity.getId()),
                                              Collections.singletonList(testuser1Id),
                                              null,
                                              date.plusHours(1),
                                              date.plusMinutes(90),
                                              0);
    List<Event> events = agendaEventService.getEvents(eventFilter,
                                                      ZoneId.systemDefault(),
                                                      Long.parseLong(testuser1Identity.getId()));
    assertNotNull(events);
    assertEquals(1, events.size());

    Event occurrenceEvent = events.get(0);
    assertEquals(0, occurrenceEvent.getId());
    assertEquals(event1.getId(), occurrenceEvent.getParentId());

    eventFilter = new EventFilter(Long.parseLong(testuser1Identity.getId()),
                                  Collections.singletonList(testuser1Id),
                                  null,
                                  date.plusHours(1),
                                  date.plusMinutes(90),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser1Identity.getId()));
    assertNotNull(events);
    assertEquals(1, events.size());

    assertEquals(0, occurrenceEvent.getId());
    assertEquals(event1.getId(), occurrenceEvent.getParentId());

    event = newEventInstance(start, start, true);
    createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity);

    eventFilter = new EventFilter(Long.parseLong(testuser1Identity.getId()),
                                  Collections.singletonList(testuser1Id),
                                  null,
                                  date.plusHours(1),
                                  date.plusMinutes(90),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser1Identity.getId()));
    assertNotNull(events);
    assertEquals(2, events.size());

    eventFilter = new EventFilter(Long.parseLong(testuser1Identity.getId()),
                                  Collections.singletonList(testuser1Id),
                                  null,
                                  date.plusHours(1),
                                  date.plusMinutes(90).plusDays(1),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser1Identity.getId()));
    assertNotNull(events);
    assertEquals(4, events.size());
  }

  @Test
  public void testGetEventsByOwnersAndAttendee() throws Exception { // NOSONAR
    ZonedDateTime date = getDate();

    ZonedDateTime start = date.withNano(0);
    ZonedDateTime end = start.plusHours(2);

    long testuser1Id = Long.parseLong(testuser1Identity.getId());
    try {
      EventFilter eventFilter = new EventFilter(testuser1Id,
                                                Collections.singletonList(Long.parseLong(spaceIdentity.getId())),
                                                null,
                                                date.plusHours(1),
                                                date.plusMinutes(90),
                                                0);
      agendaEventService.getEvents(eventFilter,
                                   ZoneId.systemDefault(),
                                   Long.parseLong(testuser2Identity.getId()));
      fail("User 'testuser2' shouldn't be able to access calendar of user 'testuser1'");
    } catch (IllegalAccessException e) {
      // Expected
    }

    try {
      EventFilter eventFilter = new EventFilter(Long.parseLong(testuser5Identity.getId()),
                                                Collections.singletonList(Long.parseLong(spaceIdentity.getId())),
                                                null,
                                                date.plusHours(1),
                                                date.plusMinutes(90),
                                                0);
      agendaEventService.getEvents(eventFilter,
                                   ZoneId.systemDefault(),
                                   Long.parseLong(testuser5Identity.getId()));
      fail("User 'testuser2' shouldn't be able to access calendar of user 'testuser1'");
    } catch (IllegalAccessException e) {
      // Expected
    }

    Event event = newEventInstance(start, end, false);
    event.setCalendarId(spaceCalendar.getId());
    event = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity);
    event = agendaEventService.getEventById(event.getId(),
                                            null,
                                            Long.parseLong(testuser1Identity.getId()));

    EventFilter eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                              Collections.singletonList(Long.parseLong(spaceIdentity.getId())),
                                              null,
                                              date.plusHours(1),
                                              date.plusMinutes(90),
                                              0);
    List<Event> events = agendaEventService.getEvents(eventFilter,
                                                      ZoneId.systemDefault(),
                                                      Long.parseLong(testuser2Identity.getId()));

    assertNotNull(events);
    assertEquals(1, events.size());

    eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                  Collections.singletonList(Long.parseLong(testuser2Identity.getId())),
                                  null,
                                  date.plusHours(1),
                                  date.plusMinutes(90),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser2Identity.getId()));
    assertNotNull(events);
    assertEquals(0, events.size());

    eventFilter = new EventFilter(Long.parseLong(testuser3Identity.getId()),
                                  Collections.singletonList(Long.parseLong(spaceIdentity.getId())),
                                  null,
                                  date.plusHours(1),
                                  date.plusMinutes(90),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser3Identity.getId()));
    assertNotNull(events);
    assertEquals(0, events.size());

    List<EventAttendee> eventAttendees = agendaEventAttendeeService.getEventAttendees(event.getId()).getEventAttendees();
    eventAttendees.add(new EventAttendee(0, event.getId(), Long.parseLong(spaceIdentity.getId()), null));
    agendaEventAttendeeService.saveEventAttendees(event,
                                                  eventAttendees,
                                                  testuser1Id,
                                                  false,
                                                  false,
                                                  new AgendaEventModification(event.getId(),
                                                                              event.getCalendarId(),
                                                                              testuser1Id,
                                                                              Collections.singleton(AgendaEventModificationType.ADDED)));

    eventFilter = new EventFilter(Long.parseLong(testuser3Identity.getId()),
                                  Collections.singletonList(Long.parseLong(spaceIdentity.getId())),
                                  null,
                                  date.plusHours(1),
                                  date.plusMinutes(90),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser3Identity.getId()));
    assertNotNull(events);
    assertEquals(1, events.size());
  }

  @Test
  public void testGetEventsByLimit() throws Exception { // NOSONAR
    ZonedDateTime date = getDate();
    ZonedDateTime start = date.withNano(0);
    ZonedDateTime end = start.plusHours(2);

    Event event = newEventInstance(start, end, false);
    event.setRecurrence(new EventRecurrence(0,
                                            null,
                                            0,
                                            EventRecurrenceType.DAILY,
                                            EventRecurrenceFrequency.DAILY,
                                            2,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null));
    event.setCalendarId(spaceCalendar.getId());
    createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity);

    EventFilter eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                              Collections.singletonList(Long.parseLong(spaceIdentity.getId())),
                                              null,
                                              date.plusHours(1),
                                              null,
                                              10);
    List<Event> events = agendaEventService.getEvents(eventFilter,
                                                      ZoneId.systemDefault(),
                                                      Long.parseLong(testuser2Identity.getId()));

    assertNotNull(events);
    assertEquals(10, events.size());
  }

  @Test
  public void testGetEventsByAttendee() throws Exception { // NOSONAR
    ZonedDateTime date = getDate();

    ZonedDateTime start = date.withNano(0);
    ZonedDateTime end = start.plusHours(2);

    long testuser1Id = Long.parseLong(testuser1Identity.getId());
    try {
      EventFilter eventFilter = new EventFilter(testuser1Id,
                                                null,
                                                null,
                                                date.plusHours(1),
                                                date.plusMinutes(90),
                                                0);
      agendaEventService.getEvents(eventFilter,
                                   ZoneId.systemDefault(),
                                   Long.parseLong(testuser2Identity.getId()));
      fail("User 'testuser2' shouldn't be able to access calendar of user 'testuser1'");
    } catch (IllegalAccessException e) {
      // Expected
    }

    Event event = newEventInstance(start, end, false);
    event.setCalendarId(spaceCalendar.getId());
    event = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser1Identity, testuser2Identity);
    event = agendaEventService.getEventById(event.getId(),
                                            null,
                                            Long.parseLong(testuser1Identity.getId()));

    EventFilter eventFilter = new EventFilter(Long.parseLong(testuser2Identity.getId()),
                                              null,
                                              null,
                                              date.plusHours(1),
                                              date.plusMinutes(90),
                                              0);
    List<Event> events = agendaEventService.getEvents(eventFilter,
                                                      ZoneId.systemDefault(),
                                                      Long.parseLong(testuser2Identity.getId()));
    assertNotNull(events);
    assertEquals(1, events.size());

    eventFilter = new EventFilter(Long.parseLong(testuser3Identity.getId()),
                                  null,
                                  null,
                                  date.plusHours(1),
                                  date.plusMinutes(90),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser3Identity.getId()));
    assertNotNull(events);
    assertEquals(0, events.size());

    List<EventAttendee> eventAttendees = agendaEventAttendeeService.getEventAttendees(event.getId()).getEventAttendees();
    eventAttendees.add(new EventAttendee(0, event.getId(), Long.parseLong(spaceIdentity.getId()), null));
    agendaEventAttendeeService.saveEventAttendees(event,
                                                  eventAttendees,
                                                  testuser1Id,
                                                  false,
                                                  false,
                                                  new AgendaEventModification(event.getId(),
                                                                              event.getCalendarId(),
                                                                              testuser1Id,
                                                                              Collections.singleton(AgendaEventModificationType.ADDED)));

    eventFilter = new EventFilter(Long.parseLong(testuser3Identity.getId()),
                                  null,
                                  null,
                                  date.plusHours(1),
                                  date.plusMinutes(90),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser3Identity.getId()));
    assertNotNull(events);
    assertEquals(1, events.size());

    eventFilter = new EventFilter(Long.parseLong(testuser4Identity.getId()),
                                  null,
                                  null,
                                  date.plusHours(1),
                                  date.plusMinutes(90),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser4Identity.getId()));
    assertNotNull(events);
    assertEquals(0, events.size());

    eventAttendees = agendaEventAttendeeService.getEventAttendees(event.getId()).getEventAttendees();
    eventAttendees.add(new EventAttendee(0, event.getId(), Long.parseLong(testuser4Identity.getId()), null));
    agendaEventAttendeeService.saveEventAttendees(event,
                                                  eventAttendees,
                                                  testuser1Id,
                                                  false,
                                                  false,
                                                  new AgendaEventModification(event.getId(),
                                                                              event.getCalendarId(),
                                                                              testuser1Id,
                                                                              Collections.singleton(AgendaEventModificationType.ADDED)));

    eventFilter = new EventFilter(Long.parseLong(testuser4Identity.getId()),
                                  null,
                                  null,
                                  date.plusHours(1),
                                  date.plusMinutes(90),
                                  0);
    events = agendaEventService.getEvents(eventFilter,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser4Identity.getId()));
    assertNotNull(events);
    assertEquals(1, events.size());
  }

  @Test
  public void testGetEventsByResponseTypes() throws Exception {
    ZonedDateTime date = getDate();

    ZonedDateTime start = date.withNano(0);
    ZonedDateTime end = start.plusHours(2);

    Event event = newEventInstance(start, end, false);
    event = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser2Identity, testuser3Identity);

    List<EventAttendeeResponse> responseTypes = new ArrayList<>();
    List<Event> events = new ArrayList<>();
    agendaEventAttendeeService.sendEventResponse(event.getId(),
                                                 Long.parseLong(testuser3Identity.getId()),
                                                 EventAttendeeResponse.TENTATIVE);
    responseTypes.add(EventAttendeeResponse.TENTATIVE);
    EventFilter eventFilter = new EventFilter(Long.parseLong(testuser3Identity.getId()), null, responseTypes, start, end, 0);
    try {
      events = agendaEventService.getEvents(eventFilter,
                                            ZoneId.systemDefault(),
                                            Long.parseLong(testuser3Identity.getId()));
    } catch (IllegalAccessException e) {
      // Expected
    }
    assertNotNull(events);
    assertEquals(1, events.size());

    event = newEventInstance(start, end, false);
    Event event1 = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser2Identity, testuser3Identity);
    agendaEventAttendeeService.sendEventResponse(event1.getId(),
                                                 Long.parseLong(testuser3Identity.getId()),
                                                 EventAttendeeResponse.TENTATIVE);

    List<EventAttendeeResponse> responseTypes1 = new ArrayList<>();
    responseTypes1.add(EventAttendeeResponse.TENTATIVE);
    EventFilter eventFilter1 = new EventFilter(Long.parseLong(testuser3Identity.getId()), null, responseTypes1, start, end, 0);
    events = agendaEventService.getEvents(eventFilter1,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser3Identity.getId()));

    assertNotNull(events);
    assertEquals(2, events.size());

    event = newEventInstance(start, end, false);
    Event event2 = createEvent(event.clone(), Long.parseLong(testuser1Identity.getId()), testuser2Identity, testuser3Identity);
    agendaEventAttendeeService.sendEventResponse(event2.getId(),
                                                 Long.parseLong(testuser3Identity.getId()),
                                                 EventAttendeeResponse.ACCEPTED);
    List<EventAttendeeResponse> responseTypes2 = new ArrayList<>();
    responseTypes2.add(EventAttendeeResponse.TENTATIVE);
    responseTypes2.add(EventAttendeeResponse.ACCEPTED);
    EventFilter eventFilter2 = new EventFilter(Long.parseLong(testuser3Identity.getId()), null, responseTypes2, start, end, 0);
    events = agendaEventService.getEvents(eventFilter2,
                                          ZoneId.systemDefault(),
                                          Long.parseLong(testuser3Identity.getId()));
    assertNotNull(events);
    assertEquals(3, events.size());
  }

  @Test
  public void testCountPendingEvents() throws Exception {
    ZonedDateTime start = getDate();
    ZonedDateTime end = start.plusHours(1);
    Event event = newEventInstance(start, end, false);
    event.setCalendarId(spaceCalendar.getId());
    long userIdentityId = Long.parseLong(testuser1Identity.getId());
    event = createEvent(event, userIdentityId, spaceIdentity, testuser4Identity);
    long eventId = event.getId();

    agendaEventAttendeeService.sendEventResponse(eventId, userIdentityId, EventAttendeeResponse.DECLINED);
    agendaEventAttendeeService.sendEventResponse(eventId,
                                                 Long.parseLong(testuser3Identity.getId()),
                                                 EventAttendeeResponse.ACCEPTED);

    long countPendingEvents = agendaEventService.countPendingEvents(null, userIdentityId);
    assertEquals(0, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser2Identity.getId()));
    assertEquals(1, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser3Identity.getId()));
    assertEquals(0, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser4Identity.getId()));
    assertEquals(1, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser5Identity.getId()));
    assertEquals(0, countPendingEvents);

    ZonedDateTime occurrenceId = start.plusDays(1);
    agendaEventService.saveEventExceptionalOccurrence(eventId, occurrenceId);
    agendaEventService.saveEventExceptionalOccurrence(eventId, occurrenceId.plusDays(1));
    Event exceptionalOccurrenceEvent = agendaEventService.getExceptionalOccurrenceEvent(eventId, occurrenceId);
    assertNotNull(exceptionalOccurrenceEvent);
    assertNotNull(exceptionalOccurrenceEvent.getOccurrence());

    countPendingEvents = agendaEventService.countPendingEvents(null, userIdentityId);
    assertEquals(0, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser2Identity.getId()));
    assertEquals(1, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser3Identity.getId()));
    assertEquals(0, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser4Identity.getId()));
    assertEquals(1, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser5Identity.getId()));
    assertEquals(0, countPendingEvents);

    String exceptionalEventEndDateRFC3339 = AgendaDateUtils.toRFC3339Date(exceptionalOccurrenceEvent.getEnd().plusHours(1));
    Map<String, List<String>> dateFields = getFields("end", exceptionalEventEndDateRFC3339);
    agendaEventService.updateEventFields(exceptionalOccurrenceEvent.getId(), dateFields, false, false, userIdentityId);

    countPendingEvents = agendaEventService.countPendingEvents(null, userIdentityId);
    assertEquals(0, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser2Identity.getId()));
    assertEquals(2, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser3Identity.getId()));
    assertEquals(1, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser4Identity.getId()));
    assertEquals(2, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser5Identity.getId()));
    assertEquals(0, countPendingEvents);

    exceptionalOccurrenceEvent = agendaEventService.getEventById(exceptionalOccurrenceEvent.getId());
    List<EventAttendee> eventAttendees = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(eventId)
                                                                                   .getEventAttendees());
    eventAttendees.add(new EventAttendee(0,
                                         0,
                                         Long.parseLong(testuser5Identity.getId()),
                                         null));

    agendaEventService.updateEvent(exceptionalOccurrenceEvent,
                                   eventAttendees,
                                   null,
                                   null,
                                   null,
                                   null,
                                   false,
                                   userIdentityId);
    countPendingEvents = agendaEventService.countPendingEvents(null, userIdentityId);
    assertEquals(0, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser2Identity.getId()));
    assertEquals(2, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser3Identity.getId()));
    assertEquals(1, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser4Identity.getId()));
    assertEquals(2, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser5Identity.getId()));
    assertEquals(1, countPendingEvents);
  }

  @Test
  public void testCountPastPendingEvents() throws Exception {
    ZonedDateTime start = ZonedDateTime.now().minusHours(1);
    ZonedDateTime end = ZonedDateTime.now().minusMinutes(1);
    Event event = newEventInstance(start, end, false);
    event.setCalendarId(spaceCalendar.getId());
    event.setRecurrence(null);
    long userIdentityId = Long.parseLong(testuser1Identity.getId());
    event = createEvent(event, userIdentityId, spaceIdentity, testuser4Identity);
    long eventId = event.getId();

    agendaEventAttendeeService.sendEventResponse(eventId, userIdentityId, EventAttendeeResponse.DECLINED);
    agendaEventAttendeeService.sendEventResponse(eventId,
                                                 Long.parseLong(testuser3Identity.getId()),
                                                 EventAttendeeResponse.ACCEPTED);

    long countPendingEvents = agendaEventService.countPendingEvents(null, userIdentityId);
    assertEquals(0, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser2Identity.getId()));
    assertEquals(0, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser3Identity.getId()));
    assertEquals(0, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser4Identity.getId()));
    assertEquals(0, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(null, Long.parseLong(testuser5Identity.getId()));
    assertEquals(0, countPendingEvents);
  }

  @Test
  public void testGetPendingEvents() throws Exception {
    ZonedDateTime start = getDate();
    ZonedDateTime end = start.plusHours(1);
    Event event = newEventInstance(start, end, false);
    event.setCalendarId(spaceCalendar.getId());
    long userIdentityId = Long.parseLong(testuser1Identity.getId());
    event = createEvent(event, userIdentityId, spaceIdentity, testuser4Identity);
    long eventId = event.getId();

    agendaEventAttendeeService.sendEventResponse(eventId, userIdentityId, EventAttendeeResponse.DECLINED);
    agendaEventAttendeeService.sendEventResponse(eventId,
                                                 Long.parseLong(testuser3Identity.getId()),
                                                 EventAttendeeResponse.ACCEPTED);

    List<Event> pendingEvents = agendaEventService.getPendingEvents(null, userIdentityId, ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser2Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(1, pendingEvents.size());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser3Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser4Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(1, pendingEvents.size());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser5Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());

    ZonedDateTime occurrenceId = start.plusDays(1);
    agendaEventService.saveEventExceptionalOccurrence(eventId, occurrenceId);
    agendaEventService.saveEventExceptionalOccurrence(eventId, occurrenceId.plusDays(1));
    Event exceptionalOccurrenceEvent = agendaEventService.getExceptionalOccurrenceEvent(eventId, occurrenceId);
    assertNotNull(exceptionalOccurrenceEvent);
    assertNotNull(exceptionalOccurrenceEvent.getOccurrence());

    pendingEvents = agendaEventService.getPendingEvents(null, userIdentityId, ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser2Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(1, pendingEvents.size());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser3Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser4Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(1, pendingEvents.size());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser5Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());

    String exceptionalEventEndDateRFC3339 = AgendaDateUtils.toRFC3339Date(exceptionalOccurrenceEvent.getEnd().plusHours(1));
    Map<String, List<String>> dateFields = getFields("end", exceptionalEventEndDateRFC3339);
    agendaEventService.updateEventFields(exceptionalOccurrenceEvent.getId(), dateFields, false, false, userIdentityId);

    pendingEvents = agendaEventService.getPendingEvents(null, userIdentityId, ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser2Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(2, pendingEvents.size());
    assertEquals(exceptionalOccurrenceEvent.getId(), pendingEvents.get(0).getId());
    assertEquals(event.getId(), pendingEvents.get(1).getId());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser3Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(1, pendingEvents.size());
    assertEquals(exceptionalOccurrenceEvent.getId(), pendingEvents.get(0).getId());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser4Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(2, pendingEvents.size());
    assertEquals(exceptionalOccurrenceEvent.getId(), pendingEvents.get(0).getId());
    assertEquals(event.getId(), pendingEvents.get(1).getId());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser5Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());

    exceptionalOccurrenceEvent = agendaEventService.getEventById(exceptionalOccurrenceEvent.getId());
    List<EventAttendee> eventAttendees = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(eventId)
                                                                                   .getEventAttendees());
    eventAttendees.add(new EventAttendee(0,
                                         0,
                                         Long.parseLong(testuser5Identity.getId()),
                                         null));

    agendaEventService.updateEvent(exceptionalOccurrenceEvent,
                                   eventAttendees,
                                   null,
                                   null,
                                   null,
                                   null,
                                   false,
                                   userIdentityId);
    pendingEvents = agendaEventService.getPendingEvents(null, userIdentityId, ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser2Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(2, pendingEvents.size());
    assertEquals(exceptionalOccurrenceEvent.getId(), pendingEvents.get(0).getId());
    assertEquals(event.getId(), pendingEvents.get(1).getId());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser3Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(1, pendingEvents.size());
    assertEquals(exceptionalOccurrenceEvent.getId(), pendingEvents.get(0).getId());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser4Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(2, pendingEvents.size());
    assertEquals(exceptionalOccurrenceEvent.getId(), pendingEvents.get(0).getId());
    assertEquals(event.getId(), pendingEvents.get(1).getId());
    pendingEvents = agendaEventService.getPendingEvents(null, Long.parseLong(testuser5Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(1, pendingEvents.size());
    assertEquals(exceptionalOccurrenceEvent.getId(), pendingEvents.get(0).getId());
  }

  @Test
  public void testCountPendingEventsByOwnerIds() throws Exception {
    ZonedDateTime start = getDate();
    ZonedDateTime end = start.plusHours(1);
    Event event = newEventInstance(start, end, false);
    event.setCalendarId(spaceCalendar.getId());
    long userIdentityId = Long.parseLong(testuser1Identity.getId());
    event = createEvent(event, userIdentityId, spaceIdentity, testuser4Identity);
    long eventId = event.getId();

    agendaEventAttendeeService.sendEventResponse(eventId, userIdentityId, EventAttendeeResponse.DECLINED);
    agendaEventAttendeeService.sendEventResponse(eventId,
                                                 Long.parseLong(testuser3Identity.getId()),
                                                 EventAttendeeResponse.ACCEPTED);

    List<Long> ownerIds = Collections.singletonList(Long.parseLong(spaceIdentity.getId()));
    long countPendingEvents = agendaEventService.countPendingEvents(ownerIds, userIdentityId);
    assertEquals(0, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(ownerIds, Long.parseLong(testuser2Identity.getId()));
    assertEquals(1, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(ownerIds, Long.parseLong(testuser3Identity.getId()));
    assertEquals(0, countPendingEvents);
    try {
      agendaEventService.countPendingEvents(ownerIds, Long.parseLong(testuser4Identity.getId()));
      fail();
    } catch (IllegalAccessException e) {
      // Expected
    }
    try {
      agendaEventService.countPendingEvents(ownerIds, Long.parseLong(testuser5Identity.getId()));
      fail();
    } catch (IllegalAccessException e) {
      // Expected
    }

    ZonedDateTime occurrenceId = start.plusDays(1);
    agendaEventService.saveEventExceptionalOccurrence(eventId, occurrenceId);
    agendaEventService.saveEventExceptionalOccurrence(eventId, occurrenceId.plusDays(1));
    Event exceptionalOccurrenceEvent = agendaEventService.getExceptionalOccurrenceEvent(eventId, occurrenceId);
    assertNotNull(exceptionalOccurrenceEvent);
    assertNotNull(exceptionalOccurrenceEvent.getOccurrence());

    countPendingEvents = agendaEventService.countPendingEvents(ownerIds, userIdentityId);
    assertEquals(0, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(ownerIds, Long.parseLong(testuser2Identity.getId()));
    assertEquals(1, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(ownerIds, Long.parseLong(testuser3Identity.getId()));
    assertEquals(0, countPendingEvents);

    String exceptionalEventEndDateRFC3339 = AgendaDateUtils.toRFC3339Date(exceptionalOccurrenceEvent.getEnd().plusHours(1));
    Map<String, List<String>> dateFields = getFields("end", exceptionalEventEndDateRFC3339);
    agendaEventService.updateEventFields(exceptionalOccurrenceEvent.getId(), dateFields, false, false, userIdentityId);

    countPendingEvents = agendaEventService.countPendingEvents(ownerIds, userIdentityId);
    assertEquals(0, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(ownerIds, Long.parseLong(testuser2Identity.getId()));
    assertEquals(2, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(ownerIds, Long.parseLong(testuser3Identity.getId()));
    assertEquals(1, countPendingEvents);

    exceptionalOccurrenceEvent = agendaEventService.getEventById(exceptionalOccurrenceEvent.getId());
    List<EventAttendee> eventAttendees = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(eventId)
                                                                                   .getEventAttendees());
    eventAttendees.add(new EventAttendee(0,
                                         0,
                                         Long.parseLong(testuser5Identity.getId()),
                                         null));

    agendaEventService.updateEvent(exceptionalOccurrenceEvent,
                                   eventAttendees,
                                   null,
                                   null,
                                   null,
                                   null,
                                   false,
                                   userIdentityId);
    countPendingEvents = agendaEventService.countPendingEvents(ownerIds, userIdentityId);
    assertEquals(0, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(ownerIds, Long.parseLong(testuser2Identity.getId()));
    assertEquals(2, countPendingEvents);
    countPendingEvents = agendaEventService.countPendingEvents(ownerIds, Long.parseLong(testuser3Identity.getId()));
    assertEquals(1, countPendingEvents);
  }

  @Test
  public void testGetPendingEventsByOwnerIds() throws Exception {
    ZonedDateTime start = getDate();
    ZonedDateTime end = start.plusHours(1);
    Event event = newEventInstance(start, end, false);
    event.setCalendarId(spaceCalendar.getId());
    long userIdentityId = Long.parseLong(testuser1Identity.getId());
    event = createEvent(event, userIdentityId, spaceIdentity, testuser4Identity);
    long eventId = event.getId();

    agendaEventAttendeeService.sendEventResponse(eventId, userIdentityId, EventAttendeeResponse.DECLINED);
    agendaEventAttendeeService.sendEventResponse(eventId,
                                                 Long.parseLong(testuser3Identity.getId()),
                                                 EventAttendeeResponse.ACCEPTED);

    List<Long> ownerIds = Collections.singletonList(Long.parseLong(spaceIdentity.getId()));
    List<Event> pendingEvents = agendaEventService.getPendingEvents(ownerIds, userIdentityId, ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());
    pendingEvents =
                  agendaEventService.getPendingEvents(ownerIds, Long.parseLong(testuser2Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(1, pendingEvents.size());
    pendingEvents =
                  agendaEventService.getPendingEvents(ownerIds, Long.parseLong(testuser3Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());

    try {
      agendaEventService.getPendingEvents(ownerIds, Long.parseLong(testuser4Identity.getId()), ZoneOffset.UTC, 0, 10);
      fail();
    } catch (IllegalAccessException e) {
      // Expected
    }
    try {
      agendaEventService.getPendingEvents(ownerIds, Long.parseLong(testuser5Identity.getId()), ZoneOffset.UTC, 0, 10);
      fail();
    } catch (IllegalAccessException e) {
      // Expected
    }

    ZonedDateTime occurrenceId = start.plusDays(1);
    agendaEventService.saveEventExceptionalOccurrence(eventId, occurrenceId);
    agendaEventService.saveEventExceptionalOccurrence(eventId, occurrenceId.plusDays(1));
    Event exceptionalOccurrenceEvent = agendaEventService.getExceptionalOccurrenceEvent(eventId, occurrenceId);
    assertNotNull(exceptionalOccurrenceEvent);
    assertNotNull(exceptionalOccurrenceEvent.getOccurrence());

    pendingEvents = agendaEventService.getPendingEvents(ownerIds, userIdentityId, ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());
    pendingEvents =
                  agendaEventService.getPendingEvents(ownerIds, Long.parseLong(testuser2Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(1, pendingEvents.size());
    pendingEvents =
                  agendaEventService.getPendingEvents(ownerIds, Long.parseLong(testuser3Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());

    String exceptionalEventEndDateRFC3339 = AgendaDateUtils.toRFC3339Date(exceptionalOccurrenceEvent.getEnd().plusHours(1));
    Map<String, List<String>> dateFields = getFields("end", exceptionalEventEndDateRFC3339);
    agendaEventService.updateEventFields(exceptionalOccurrenceEvent.getId(), dateFields, false, false, userIdentityId);

    pendingEvents = agendaEventService.getPendingEvents(ownerIds, userIdentityId, ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());
    pendingEvents =
                  agendaEventService.getPendingEvents(ownerIds, Long.parseLong(testuser2Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(2, pendingEvents.size());
    assertEquals(exceptionalOccurrenceEvent.getId(), pendingEvents.get(0).getId());
    assertEquals(event.getId(), pendingEvents.get(1).getId());
    pendingEvents =
                  agendaEventService.getPendingEvents(ownerIds, Long.parseLong(testuser3Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(1, pendingEvents.size());
    assertEquals(exceptionalOccurrenceEvent.getId(), pendingEvents.get(0).getId());

    exceptionalOccurrenceEvent = agendaEventService.getEventById(exceptionalOccurrenceEvent.getId());
    List<EventAttendee> eventAttendees = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(eventId)
                                                                                   .getEventAttendees());
    eventAttendees.add(new EventAttendee(0,
                                         0,
                                         Long.parseLong(testuser5Identity.getId()),
                                         null));

    agendaEventService.updateEvent(exceptionalOccurrenceEvent,
                                   eventAttendees,
                                   null,
                                   null,
                                   null,
                                   null,
                                   false,
                                   userIdentityId);
    pendingEvents = agendaEventService.getPendingEvents(ownerIds, userIdentityId, ZoneOffset.UTC, 0, 10);
    assertEquals(0, pendingEvents.size());
    pendingEvents =
                  agendaEventService.getPendingEvents(ownerIds, Long.parseLong(testuser2Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(2, pendingEvents.size());
    assertEquals(exceptionalOccurrenceEvent.getId(), pendingEvents.get(0).getId());
    assertEquals(event.getId(), pendingEvents.get(1).getId());
    pendingEvents =
                  agendaEventService.getPendingEvents(ownerIds, Long.parseLong(testuser3Identity.getId()), ZoneOffset.UTC, 0, 10);
    assertEquals(1, pendingEvents.size());
    assertEquals(exceptionalOccurrenceEvent.getId(), pendingEvents.get(0).getId());
  }

  @Test
  public void testAddIcsFile() throws IOException {
    ZonedDateTime start = getDate();
    ZonedDateTime end = start.plusHours(1);
    ZoneId dstTimeZone = ZoneId.of("Europe/Paris");

    NotificationInfo notification = new NotificationInfo();
    notification.with(STORED_PARAMETER_EVENT_TITLE, "eventSummary")
            .with(STORED_PARAMETER_EVENT_CREATOR, "Root Root")
            .with(STORED_PARAMETER_EVENT_START_DATE, AgendaDateUtils.toRFC3339Date(start))
            .with(STORED_PARAMETER_EVENT_END_DATE, AgendaDateUtils.toRFC3339Date(end))
            .with(STORED_PARAMETER_EVENT_LOCATION, "eXo office, Earth");

    MessageInfo messageInfo = new MessageInfo();
    Attachment attachment = new Attachment();

    byte[] icsContent = generateIcsFile("42",
            "ownerId",
            "eventSummary",
            "eventDescription",
            AgendaDateUtils.toRFC3339Date(start),
            AgendaDateUtils.toRFC3339Date(end),
            "eventConference",
            "eventModifierId",
            "eventCreator",
            "location",
            "https://exo.example.com/portal/dw/agenda?eventId=42",
            EventAvailability.DEFAULT,
            Locale.getDefault(),
            dstTimeZone);
    attachment.setMimeType("text/calendar;charset=utf-8;method=PUBLISH");
    attachment.setInputStream(new ByteArrayInputStream(icsContent));
    messageInfo.addAttachment(attachment);
    assertNotNull(messageInfo.getAttachment());
    assertEquals(1, messageInfo.getAttachment().size());
    String text = new String(messageInfo.getAttachment().get(0).getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    List<String> lines = text.contains("\r\n") ? List.of(text.split("\r\n")) : List.of(text.split("\n"));
    String dtStart = lines.stream().filter(s -> s.contains("DTSTART;TZID")).findAny().get();
    String dtEnd = lines.stream().filter(s -> s.contains("DTEND;TZID")).findAny().get();
    assertNotNull(dtStart);
    assertNotNull(dtEnd);
    String icsStartDate = dtStart.substring(dtStart.indexOf(":") + 1);
    String icsEndDate = dtEnd.substring(dtEnd.indexOf(":") + 1);

    String startDateRFC3339 = notification.getValueOwnerParameter(STORED_PARAMETER_EVENT_START_DATE);
    ZonedDateTime startDate = ZonedDateTime.parse(startDateRFC3339).withZoneSameInstant(dstTimeZone);
    String startDateFormatted = AgendaDateUtils.formatDateTimeWithSeconds(startDate);

    String endDateRFC3339 = notification.getValueOwnerParameter(STORED_PARAMETER_EVENT_END_DATE);
    ZonedDateTime endDate = ZonedDateTime.parse(endDateRFC3339).withZoneSameInstant(dstTimeZone);
    String endDateFormatted = AgendaDateUtils.formatDateTimeWithSeconds(endDate);

    assertEquals(icsStartDate, startDateFormatted);
    assertEquals(icsEndDate, endDateFormatted);
  }

  /**
   * Reads the iCalendar document eXo would mail for an event, already unfolded
   * so a property can be matched whole.
   *
   * <p>
   * RFC 5545 &sect;3.1 lets a writer break any line after 75 octets and
   * continue it with a leading space, which the eXo writer does: without
   * unfolding, a DESCRIPTION long enough to be broken cannot be asserted on.
   *
   * @param eventDescription description to pass to the generator, HTML as the
   *          editor would store it
   * @param userLocale locale the labels are read in
   * @param eventModifierId identity id to write as ORGANIZER, blank for none
   * @return the unfolded document
   */
  private String generateIcs(String eventDescription, Locale userLocale, String eventModifierId) {
    return generateIcs(eventDescription, userLocale, eventModifierId, EVENT_LINK);
  }

  /**
   * The same, choosing what link back to eXo the document is given — null
   * standing for the guest case, where the caller withholds it.
   *
   * @param eventDescription description to pass to the generator, HTML as the
   *          editor would store it
   * @param userLocale locale the labels are read in
   * @param eventModifierId identity id to write as ORGANIZER, blank for none
   * @param eventUrl link back to the event in eXo, null for a guest
   * @return the unfolded document
   */
  private String generateIcs(String eventDescription, Locale userLocale, String eventModifierId, String eventUrl) {
    return generateIcs(eventDescription, userLocale, eventModifierId, eventUrl, EventAvailability.DEFAULT);
  }

  /**
   * The same, choosing what the event does to the recipient's time.
   *
   * @param eventDescription description to pass to the generator, HTML as the
   *          editor would store it
   * @param userLocale locale the labels are read in
   * @param eventModifierId identity id to write as ORGANIZER, blank for none
   * @param eventUrl link back to the event in eXo, null for a guest
   * @param availability what the organiser chose on the form, null for an
   *          event that carries none
   * @return the unfolded document
   */
  private String generateIcs(String eventDescription,
                             Locale userLocale,
                             String eventModifierId,
                             String eventUrl,
                             EventAvailability availability) {
    ZonedDateTime start = getDate();
    ZonedDateTime end = start.plusHours(1);
    byte[] icsContent = generateIcsFile("42",
                                        spaceIdentity.getId(),
                                        "eventSummary",
                                        eventDescription,
                                        AgendaDateUtils.toRFC3339Date(start),
                                        AgendaDateUtils.toRFC3339Date(end),
                                        CONFERENCE_LINK,
                                        eventModifierId,
                                        "Root Root",
                                        "location",
                                        eventUrl,
                                        availability,
                                        userLocale,
                                        ZoneId.of("Europe/Paris"));
    String text = new String(icsContent, StandardCharsets.UTF_8);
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
   * EXO-90327: the document a recipient's calendar imports — the invitation
   * mail's <code>event.ics</code> and the <code>/ics</code> download, both
   * written by {@code Utils.generateIcsFile} — says what the organiser chose on
   * the form. A <code>FREE</code> event is transparent; <code>BUSY</code>,
   * <code>DEFAULT</code> and an event that carries none are opaque.
   * <p>
   * <strong>TRANSP has to be present, not merely correct.</strong> RFC 5545
   * §3.8.2.7 makes an absent <code>TRANSP</code> default to
   * <code>OPAQUE</code>, so the document that omits it books the slot — which
   * is what this generator did before EXO-90327, and what no test could see,
   * because a missing property and a busy one are the same answer. The pin
   * therefore asserts the line, not just the value.
   *
   */
  @Test
  public void testIcsCarriesTheAvailabilityAsTransp() {
    Map<EventAvailability, String> expected = new LinkedHashMap<>();
    expected.put(EventAvailability.FREE, "TRANSP:TRANSPARENT");
    expected.put(EventAvailability.BUSY, "TRANSP:OPAQUE");
    expected.put(EventAvailability.DEFAULT, "TRANSP:OPAQUE");
    expected.put(null, "TRANSP:OPAQUE");

    expected.forEach((availability, line) -> {
      String ics = generateIcs("eventDescription", Locale.ENGLISH, "", EVENT_LINK, availability);
      assertEquals("availability " + availability + " must be written as " + line, line, icsProperty(ics, "TRANSP"));
    });
  }

  /**
   * A zone the calendar library does not know gives a file written in UTC, at
   * the same moment; a zone it knows is kept (EXO-98649).
   */
  @Test
  public void testIcsFileIsWrittenInUtcWhenItsZoneIsUnknownToTheLibrary() {
    ZonedDateTime start = ZonedDateTime.of(2027, 4, 12, 10, 0, 0, 0, ZoneId.of("Europe/Paris"));
    Map<String, String> expected = new LinkedHashMap<>();
    expected.put("Z", "UTC:20270412T080000");
    expected.put("+02:00", "UTC:20270412T080000");
    // Known to Java, empty in the library's table, as a zone newer than it is
    expected.put("SystemV/PST8", "UTC:20270412T080000");
    expected.put("UTC", "UTC:20270412T080000");
    expected.put("Europe/Paris", "Europe/Paris:20270412T100000");

    expected.forEach((zone, written) -> {
      String ics = new String(generateIcsFile("42",
                                              spaceIdentity.getId(),
                                              "eventSummary",
                                              null,
                                              AgendaDateUtils.toRFC3339Date(start),
                                              AgendaDateUtils.toRFC3339Date(start.plusHours(1)),
                                              null,
                                              "unknownModifier",
                                              "Root Root",
                                              "location",
                                              EVENT_LINK,
                                              EventAvailability.DEFAULT,
                                              Locale.ENGLISH,
                                              ZoneId.of(zone)),
                              StandardCharsets.UTF_8);
      // The zone component has a DTSTART of its own, before the meeting's
      String dtStart = icsProperty(ics.substring(ics.indexOf("BEGIN:VEVENT")), "DTSTART");
      assertTrue("a meeting read in " + zone + " must be written as " + written + ": " + dtStart, dtStart.endsWith(written));
    });
  }

  /**
   * PRODID must carry its value alone: the writer emits the property name
   * itself, so a value that repeats it puts PRODID:PRODID: on the wire.
   */
  @Test
  public void testIcsFileNamesTheProductOnce() {
    String ics = generateIcs(null, Locale.ENGLISH, "unknownModifier");
    String prodId = icsProperty(ics, "PRODID");
    assertNotNull("the document must name the product that wrote it", prodId);
    assertFalse("PRODID must not repeat its own property name: " + prodId, prodId.startsWith("PRODID:PRODID:"));
    assertTrue("PRODID value must be an FPI: " + prodId, prodId.startsWith("PRODID:-//"));
  }

  /**
   * The body must declare the same method as the MIME part that carries it,
   * and that method is PUBLISH: answering is done through the links in the
   * mail, not through iMIP.
   */
  @Test
  public void testIcsFileDeclaresItsMethodInTheBody() {
    String ics = generateIcs(null, Locale.ENGLISH, "unknownModifier");
    assertEquals("METHOD:PUBLISH", icsProperty(ics, "METHOD"));
  }

  /**
   * ORGANIZER carries a CAL-ADDRESS, which RFC 5545 &sect;3.3.3 defines as a
   * URI: a bare mail address has no scheme and is dropped by a client that
   * validates the value.
   */
  @Test
  public void testIcsFileWritesOrganizerAsAMailtoUri() {
    Profile profile = testuser1Identity.getProfile();
    profile.setProperty(Profile.EMAIL, "testuser1@example.com");
    identityManager.updateProfile(profile);

    String ics = generateIcs(null, Locale.ENGLISH, testuser1Identity.getId());
    String organizer = icsProperty(ics, "ORGANIZER");
    assertNotNull("the invitation must say who sent it", organizer);
    assertTrue("ORGANIZER must be a mailto: URI: " + organizer, organizer.endsWith(":mailto:testuser1@example.com"));
  }

  /**
   * DESCRIPTION is plain text by definition; the HTML flavour belongs to
   * X-ALT-DESC, which must keep carrying it.
   */
  @Test
  public void testIcsFileDescriptionIsPlainTextAndAltDescIsHtml() {
    String ics = generateIcs("<p>Bring the <b>slides</b>.</p>", Locale.ENGLISH, "unknownModifier");

    String description = icsProperty(ics, "DESCRIPTION");
    assertNotNull(description);
    assertFalse("DESCRIPTION must not carry markup: " + description, description.contains("<"));
    assertFalse("DESCRIPTION must not carry markup: " + description, description.contains("&lt;"));
    assertTrue("DESCRIPTION must keep the text of the description: " + description,
               description.contains("Bring the slides."));

    String altDescription = icsProperty(ics, "X-ALT-DESC");
    assertNotNull("the HTML flavour must still be offered", altDescription);
    assertTrue("X-ALT-DESC must carry the HTML: " + altDescription, altDescription.contains("<html><body>"));
    assertTrue("X-ALT-DESC must be typed as HTML: " + altDescription, altDescription.contains("FMTTYPE=text/html"));
  }

  /**
   * The space attribution is what the invitation is for: it must survive
   * DESCRIPTION becoming plain text.
   */
  @Test
  public void testIcsFileStillAttributesTheInvitationToItsSpace() {
    String ics = generateIcs(null, Locale.ENGLISH, "unknownModifier");
    String description = icsProperty(ics, "DESCRIPTION");
    assertNotNull(description);
    assertTrue("the sender must be named: " + description, description.contains("Root Root"));
    assertTrue("the space must be named: " + description, description.contains(space.getDisplayName()));
  }

  /**
   * An event belonging to no space attributes itself to its sender alone.
   *
   * <p>
   * The attribution used to be concatenated unconditionally, so an event on a
   * personal calendar — whose owner identity resolves to no space — read
   * "Invitation sent by Root Root in space null". Harmless-looking in a mail
   * nobody re-reads, and much less so now that the very same sentence is what
   * the CalDAV copy carries into the user's own calendar (EXO-89732): the
   * clause is dropped when there is no space to name.
   */
  @Test
  public void testIcsFileNamesNoSpaceWhenTheEventBelongsToNone() {
    byte[] icsContent = generateIcsFile("42",
                                              testuser1Identity.getId(),
                                              "eventSummary",
                                              null,
                                              AgendaDateUtils.toRFC3339Date(getDate()),
                                              AgendaDateUtils.toRFC3339Date(getDate().plusHours(1)),
                                              null,
                                              "unknownModifier",
                                              "Root Root",
                                              "location",
                                              EVENT_LINK,
                                              EventAvailability.DEFAULT,
                                              Locale.ENGLISH,
                                              ZoneId.of("Europe/Paris"));
    String ics = new String(icsContent, StandardCharsets.UTF_8).replace("\r\n ", "").replace("\n ", "");

    String description = icsProperty(ics, "DESCRIPTION");
    assertNotNull(description);
    assertTrue("the sender must still be named: " + description, description.contains("Root Root"));
    assertFalse("an absent space must not be written as the word null: " + description, description.contains("null"));
    assertFalse("and the clause introducing it must be dropped with it: " + description, description.contains("in space"));
  }

  /**
   * URL means "where this event lives" (RFC 5545 &sect;3.8.4.6), so it must
   * name the event in eXo — not the video call, which is a different thing and
   * has a property of its own.
   *
   * <p>
   * The mailed document used to set URL from the conference link, which both
   * said the wrong thing and left the event's own address out of the document
   * altogether (EXO-89751).
   */
  @Test
  public void testIcsFileUrlIsTheEventAndNotTheConference() {
    String ics = generateIcs(null, Locale.ENGLISH, "unknownModifier");

    String url = icsProperty(ics, "URL");
    assertNotNull("the mailed document must say where the event lives", url);
    assertEquals("URL must be the event in eXo", "URL:" + EVENT_LINK, url);
    assertFalse("URL must not be the conference link: " + url, url.contains(CONFERENCE_LINK));
  }

  /**
   * The link is also written into the description, beside the conference line
   * already there: many calendar clients never surface URL, and the
   * description is what a person reads.
   */
  @Test
  public void testIcsFileDescriptionCarriesTheEventLinkBesideTheConferenceOne() {
    String ics = generateIcs(null, Locale.ENGLISH, "unknownModifier");

    String description = icsProperty(ics, "DESCRIPTION");
    assertNotNull(description);
    assertTrue("the description must carry the event link: " + description, description.contains(EVENT_LINK));
    // The label reads as its key here: no resource bundle is registered in
    // the test container, and EventIcsBuilder answers the key rather than
    // failing the push. What is pinned is that the line is introduced by the
    // agenda.eventLink label at all — the English text of it lives in
    // Agenda_en.properties.
    assertTrue("and it must be labelled: " + description, description.contains("agenda.eventLink " + EVENT_LINK));
    assertTrue("the conference line must still be there: " + description, description.contains(CONFERENCE_LINK));

    String altDescription = icsProperty(ics, "X-ALT-DESC");
    assertNotNull(altDescription);
    assertTrue("the HTML flavour must carry it too: " + altDescription, altDescription.contains(EVENT_LINK));
  }

  /**
   * A guest has no eXo account, so the link lands them on a login screen. The
   * mail is the one channel that knows who it is going to, and it withholds
   * the link there — from URL and from the description alike.
   */
  @Test
  public void testIcsFileWithholdsTheEventLinkFromAGuest() {
    String ics = generateIcs(null, Locale.ENGLISH, "unknownModifier", null);

    assertNull("a guest's document must carry no URL: " + icsProperty(ics, "URL"), icsProperty(ics, "URL"));

    String description = icsProperty(ics, "DESCRIPTION");
    assertNotNull(description);
    assertFalse("nor the labelled line: " + description, description.contains("agenda.eventLink"));
    assertFalse("nor the link anywhere in it: " + description, description.contains("agenda?eventId="));
    assertTrue("the conference link is not withheld — a guest can join the call: " + description,
               description.contains(CONFERENCE_LINK));

    String altDescription = icsProperty(ics, "X-ALT-DESC");
    assertNotNull(altDescription);
    assertFalse("nor the HTML flavour of the line: " + altDescription, altDescription.contains("agenda?eventId="));
  }

  /**
   * A non-ASCII character must reach DESCRIPTION as itself.
   *
   * <p>
   * The HTML flavour runs its content through an entity encoder, so an
   * accented character becomes &amp;eacute; or &amp;#xe9;, whose semicolon the
   * iCalendar writer then escapes into \; — the character mangled twice over,
   * which is what a French recipient was shown. Plain text must be built from
   * the source values, not by unescaping the HTML one.
   */
  @Test
  public void testIcsFileDescriptionKeepsNonAsciiCharactersIntact() {
    String ics = generateIcs("<p>Réunion reportée à 20h &amp; suivante</p>", Locale.FRENCH, "unknownModifier");

    String description = icsProperty(ics, "DESCRIPTION");
    assertNotNull(description);
    assertTrue("the accented text must reach DESCRIPTION as itself: " + description,
               description.contains("Réunion reportée à 20h"));
    assertFalse("DESCRIPTION must carry no HTML entity: " + description, description.contains("&eacute"));
    assertFalse("DESCRIPTION must carry no HTML entity: " + description, description.contains("&#x"));
    assertFalse("DESCRIPTION must carry no escaped entity semicolon: " + description, description.contains("\\;"));
    assertTrue("an escaped ampersand must be decoded, not left as an entity: " + description,
               description.contains("& suivante"));
  }

  /**
   * Moving an event to another calendar through update requires the right to
   * create events in the <b>target</b> calendar (derived from the stored
   * calendar row): a user allowed to update an event must not be able to file
   * it into someone else's calendar, while moving between the user's own
   * calendars must work.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testUpdateEventMoveChecksTargetCalendarAcl() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());

    Event eventInstance = newEventInstance(start, start.plusHours(1), false);
    eventInstance.setRecurrence(null);
    Event createdEvent = createEvent(eventInstance.clone(), user1IdentityId, testuser1Identity);
    assertEquals(calendar.getId(), createdEvent.getCalendarId());

    // 1. Moving the event to another user's personal calendar must be refused
    org.exoplatform.agenda.model.Calendar user2Calendar = agendaCalendarService.getOrCreateCalendarByOwnerId(Long.parseLong(testuser2Identity.getId()));
    Event eventToMove = agendaEventService.getEventById(createdEvent.getId(), null, user1IdentityId).clone();
    eventToMove.setCalendarId(user2Calendar.getId());
    try {
      agendaEventService.updateEvent(eventToMove,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     false,
                                     user1IdentityId);
      fail("Shouldn't allow to move an event into another user's calendar");
    } catch (IllegalAccessException e) {
      // Expected
    }
    assertEquals("The event must not have moved",
                 calendar.getId(),
                 agendaEventService.getEventById(createdEvent.getId()).getCalendarId());

    // 2. Moving the event between the user's own calendars must work
    org.exoplatform.agenda.model.Calendar secondCalendar =
                                                          new org.exoplatform.agenda.model.Calendar(0, user1IdentityId, false, null, null, null, null, null, null);
    secondCalendar.setName("Second calendar");
    secondCalendar = agendaCalendarService.createCalendar(secondCalendar, testuser1Identity.getRemoteId());
    try {
      eventToMove = agendaEventService.getEventById(createdEvent.getId(), null, user1IdentityId).clone();
      eventToMove.setCalendarId(secondCalendar.getId());
      agendaEventService.updateEvent(eventToMove,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     false,
                                     user1IdentityId);
      assertEquals("The event must have moved to the user's second calendar",
                   secondCalendar.getId(),
                   agendaEventService.getEventById(createdEvent.getId()).getCalendarId());
    } finally {
      agendaCalendarService.deleteCalendarById(secondCalendar.getId());
      agendaCalendarService.deleteCalendarById(user2Calendar.getId());
    }
  }

  /**
   * Moving an event to another calendar through a field patch (the
   * {@code calendarId} field of {@code PATCH /v1/agenda/events/{id}}) requires
   * the right to create events in the target calendar, as the full update does
   * (EXO-90381): the creator of an event may not file it into a space calendar
   * where they aren't a redactor, nor into another user's personal calendar. A
   * target calendar that doesn't exist is still reported as such, before any
   * permission is checked.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testUpdateEventFieldsMoveIntoCalendarWithoutCreateRightIsRefused() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());

    Event eventInstance = newEventInstance(start, start.plusHours(1), false);
    eventInstance.setRecurrence(null);
    Event createdEvent = createEvent(eventInstance.clone(), user1IdentityId, testuser1Identity);
    long eventId = createdEvent.getId();
    assertEquals(calendar.getId(), createdEvent.getCalendarId());

    // A space with a redactor: its other members can no longer add events
    spaceService.addRedactor(space, testuser3Identity.getRemoteId());
    assertTrue("testuser1 can update the event he created", agendaEventService.canUpdateEvent(createdEvent, user1IdentityId));
    assertFalse("testuser1 isn't a redactor of the space", agendaEventService.canCreateEvent(spaceCalendar, user1IdentityId));

    // 1. Into a space calendar where the user isn't a redactor
    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("calendarId", String.valueOf(spaceCalendar.getId())),
                                           false,
                                           false,
                                           user1IdentityId);
      fail("Shouldn't allow to move an event into a space calendar where the user can't create events");
    } catch (IllegalAccessException e) {
      // Expected
    }
    assertEquals("The event must not have moved", calendar.getId(), agendaEventService.getEventById(eventId).getCalendarId());

    // 1b. A patch that changes another field first stores nothing either
    Map<String, List<String>> fields = new LinkedHashMap<>();
    fields.put("summary", Collections.singletonList("Patched before the refused move"));
    fields.put("calendarId", Collections.singletonList(String.valueOf(spaceCalendar.getId())));
    try {
      agendaEventService.updateEventFields(eventId, fields, false, false, user1IdentityId);
      fail("Shouldn't allow to move an event into a space calendar where the user can't create events");
    } catch (IllegalAccessException e) {
      // Expected
    }
    Event storedEvent = agendaEventService.getEventById(eventId);
    assertEquals("The event must not have moved", calendar.getId(), storedEvent.getCalendarId());
    assertEquals("A field patched before the refused move must not be stored",
                 createdEvent.getSummary(),
                 storedEvent.getSummary());

    // 2. Into another user's personal calendar
    org.exoplatform.agenda.model.Calendar user2Calendar =
                                                         agendaCalendarService.getOrCreateCalendarByOwnerId(Long.parseLong(testuser2Identity.getId()));
    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("calendarId", String.valueOf(user2Calendar.getId())),
                                           false,
                                           false,
                                           user1IdentityId);
      fail("Shouldn't allow to move an event into another user's calendar");
    } catch (IllegalAccessException e) {
      // Expected
    } finally {
      agendaCalendarService.deleteCalendarById(user2Calendar.getId());
    }
    assertEquals("The event must not have moved", calendar.getId(), agendaEventService.getEventById(eventId).getCalendarId());

    // 3. A target calendar that doesn't exist is reported as not found
    assertThrows(IllegalArgumentException.class,
                 () -> agendaEventService.updateEventFields(eventId,
                                                            getFields("calendarId", String.valueOf(Integer.MAX_VALUE)),
                                                            false,
                                                            false,
                                                            user1IdentityId));
  }

  /**
   * The full update of an event stays refused when it moves the event into a
   * space calendar where the user isn't a redactor (EXO-90381), as it already
   * was for another user's personal calendar.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testUpdateEventMoveIntoSpaceCalendarWithoutCreateRightIsRefused() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());

    Event eventInstance = newEventInstance(start, start.plusHours(1), false);
    eventInstance.setRecurrence(null);
    Event createdEvent = createEvent(eventInstance.clone(), user1IdentityId, testuser1Identity);
    long eventId = createdEvent.getId();

    spaceService.addRedactor(space, testuser3Identity.getRemoteId());
    assertFalse("testuser1 isn't a redactor of the space", agendaEventService.canCreateEvent(spaceCalendar, user1IdentityId));

    Event eventToMove = agendaEventService.getEventById(eventId, null, user1IdentityId).clone();
    eventToMove.setCalendarId(spaceCalendar.getId());
    try {
      agendaEventService.updateEvent(eventToMove,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     false,
                                     user1IdentityId);
      fail("Shouldn't allow to move an event into a space calendar where the user can't create events");
    } catch (IllegalAccessException e) {
      // Expected
    }
    assertEquals("The event must not have moved", calendar.getId(), agendaEventService.getEventById(eventId).getCalendarId());
  }

  /**
   * "Attendees can modify the event" lets an attendee change a space event,
   * not take it out of the space into their own calendar (EXO-90149): the
   * move is refused and the event's permissions say so, while the attendee
   * keeps the right to edit it in place.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testUpdateEventMoveOutOfSpaceByAttendeeOnlyIsRefused() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());

    Event eventInstance = newEventInstance(start, start.plusHours(1), false);
    eventInstance.setRecurrence(null);
    eventInstance.setCalendarId(spaceCalendar.getId());
    eventInstance.setAllowAttendeeToUpdate(true);
    long eventId = createEvent(eventInstance, user1IdentityId, testuser2Identity).getId();
    org.exoplatform.agenda.model.Calendar user2Calendar = agendaCalendarService.getOrCreateCalendarByOwnerId(user2IdentityId);

    Event eventToMove = agendaEventService.getEventById(eventId, null, user2IdentityId).clone();
    assertTrue("The attendee may edit the event", eventToMove.getAcl().isCanEdit());
    assertFalse("The attendee may not move the event", eventToMove.getAcl().isCanMove());
    eventToMove.setCalendarId(user2Calendar.getId());
    try {
      agendaEventService.updateEvent(eventToMove,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     false,
                                     user2IdentityId);
      fail("Shouldn't allow an attendee to move a space event into their own calendar");
    } catch (IllegalAccessException e) {
      // Expected
    }
    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("calendarId", String.valueOf(user2Calendar.getId())),
                                           false,
                                           false,
                                           user2IdentityId);
      fail("Shouldn't allow an attendee to move a space event into their own calendar through a field patch");
    } catch (IllegalAccessException e) {
      // Expected
    }
    assertEquals("The event must not have moved", spaceCalendar.getId(), agendaEventService.getEventById(eventId).getCalendarId());

    EventFilter filter = new EventFilter(user2IdentityId, null, null, start.minusHours(1), start.plusHours(2), 0);
    List<Event> listedEvents = agendaEventService.getEvents(filter, ZoneOffset.UTC, user2IdentityId);
    Event listedEvent = listedEvents.stream().filter(listed -> listed.getId() == eventId).findFirst().orElse(null);
    assertNotNull("The attendee lists the event", listedEvent);
    assertTrue("The attendee may edit the listed event", listedEvent.getAcl().isCanEdit());
    assertFalse("The attendee may not move the listed event", listedEvent.getAcl().isCanMove());
  }

  /**
   * Redacting in a space is not managing it (EXO-90149): an attendee who is an
   * explicit redactor of the space, but neither the event's creator nor a
   * manager of the space, may edit the space event and not move it out.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testUpdateEventMoveOutOfSpaceByRedactorAttendeeIsRefused() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());

    Event eventInstance = newEventInstance(start, start.plusHours(1), false);
    eventInstance.setRecurrence(null);
    eventInstance.setCalendarId(spaceCalendar.getId());
    eventInstance.setAllowAttendeeToUpdate(true);
    long eventId = createEvent(eventInstance, user1IdentityId, testuser2Identity).getId();
    spaceService.addRedactor(space, testuser2Identity.getRemoteId());
    assertTrue("testuser2 is a redactor of the space", agendaEventService.canCreateEvent(spaceCalendar, user2IdentityId));
    org.exoplatform.agenda.model.Calendar user2Calendar = agendaCalendarService.getOrCreateCalendarByOwnerId(user2IdentityId);

    Event eventToMove = agendaEventService.getEventById(eventId, null, user2IdentityId);
    assertTrue("The redactor attendee may edit the event", eventToMove.getAcl().isCanEdit());
    assertFalse("The redactor attendee may not move the event", eventToMove.getAcl().isCanMove());
    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("calendarId", String.valueOf(user2Calendar.getId())),
                                           false,
                                           false,
                                           user2IdentityId);
      fail("Shouldn't allow a redactor who only attends the event to move it out of the space");
    } catch (IllegalAccessException e) {
      // Expected
    }
    assertEquals("The event must not have moved", spaceCalendar.getId(), agendaEventService.getEventById(eventId).getCalendarId());
  }

  /**
   * The same holds the other way (EXO-90149): an attendee allowed to modify
   * someone's personal event may not file it into a space, even one where
   * they may create events.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testUpdateEventMoveOutOfPersonalCalendarByAttendeeOnlyIsRefused() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());

    Event eventInstance = newEventInstance(start, start.plusHours(1), false);
    eventInstance.setRecurrence(null);
    eventInstance.setAllowAttendeeToUpdate(true);
    long eventId = createEvent(eventInstance, user1IdentityId, testuser2Identity).getId();
    assertTrue("testuser2 may create events in the space", agendaEventService.canCreateEvent(spaceCalendar, user2IdentityId));

    try {
      agendaEventService.updateEventFields(eventId,
                                           getFields("calendarId", String.valueOf(spaceCalendar.getId())),
                                           false,
                                           false,
                                           user2IdentityId);
      fail("Shouldn't allow an attendee to file someone's personal event into a space");
    } catch (IllegalAccessException e) {
      // Expected
    }
    assertEquals("The event must not have moved", calendar.getId(), agendaEventService.getEventById(eventId).getCalendarId());
  }

  /**
   * An exceptional occurrence filed into another calendar takes its date out
   * of the series' calendar for everyone (EXO-90149): an attendee allowed to
   * modify a space series may change a date in place, not file it into their
   * own calendar.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateOccurrenceOutOfSpaceSeriesByAttendeeOnlyIsRefused() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());

    Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
    seriesInstance.setCalendarId(spaceCalendar.getId());
    seriesInstance.setAllowAttendeeToUpdate(true);
    Event series = createEvent(seriesInstance, user1IdentityId, testuser2Identity);
    long seriesId = series.getId();
    org.exoplatform.agenda.model.Calendar user2Calendar = agendaCalendarService.getOrCreateCalendarByOwnerId(user2IdentityId);

    ZonedDateTime periodStart = start.minusDays(1);
    ZonedDateTime periodEnd = start.plusDays(5);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                             periodStart,
                                                                             periodEnd,
                                                                             series.getTimeZoneId(),
                                                                             0);
    assertTrue("The series must have several occurrences", occurrences.size() > 1);
    try {
      createEvent(newOccurrenceInstance(seriesId, occurrences.get(1), user2Calendar.getId()), user2IdentityId);
      fail("Shouldn't allow an attendee to file an occurrence of a space series into their own calendar");
    } catch (IllegalAccessException e) {
      // Expected
    }
    assertEquals("The series must keep all its dates",
                 occurrences.size(),
                 agendaEventService.getEventOccurrencesInPeriod(series, periodStart, periodEnd, series.getTimeZoneId(), 0)
                                   .size());
  }

  /**
   * Amending one date of a space series does not buy the move right
   * (EXO-90149). An attendee allowed to update the series may file an
   * exceptional occurrence in the series' own calendar, which keeps the
   * series' creator, the date's row being the series' copy at that date. On
   * a row whose creator is the attendee, as a date saved alone was written
   * before EXO-91879, the move right must still be read on the series, or
   * that creator title would take the date out of the space for every
   * member. The series' own creator keeps the move, though they are not the
   * creator of the date somebody else amended.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testMoveAmendedOccurrenceOfSpaceSeriesByAttendeeOnlyIsRefused() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());

    Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
    seriesInstance.setCalendarId(spaceCalendar.getId());
    seriesInstance.setAllowAttendeeToUpdate(true);
    Event series = createEvent(seriesInstance, user1IdentityId, testuser2Identity);
    long seriesId = series.getId();
    org.exoplatform.agenda.model.Calendar user2Calendar = agendaCalendarService.getOrCreateCalendarByOwnerId(user2IdentityId);

    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                             start.minusDays(1),
                                                                             start.plusDays(5),
                                                                             series.getTimeZoneId(),
                                                                             0);
    assertTrue("The series must have several occurrences", occurrences.size() > 1);

    // The attendee amends one date in place: allowed, and the date keeps the
    // series' creator
    Event amended = createEvent(newOccurrenceInstance(seriesId, occurrences.get(1), spaceCalendar.getId()), user2IdentityId);
    assertEquals("The amendment must keep the series' creator",
                 user1IdentityId,
                 amended.getCreatorId());
    // A row whose creator is the attendee, as a date saved alone was written
    // before EXO-91879
    Event storedAmendment = agendaEventStorage.getEventById(amended.getId());
    storedAmendment.setCreatorId(user2IdentityId);
    agendaEventStorage.updateEvent(storedAmendment);
    assertEquals(user2IdentityId, agendaEventService.getEventById(amended.getId()).getCreatorId());

    Event asAttendee = agendaEventService.getEventById(amended.getId(), null, user2IdentityId).clone();
    assertFalse("Amending a date must not give the attendee the move right the series denies them",
                asAttendee.getAcl().isCanMove());
    asAttendee.setCalendarId(user2Calendar.getId());
    try {
      agendaEventService.updateEvent(asAttendee,
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     Collections.emptyList(),
                                     null,
                                     null,
                                     false,
                                     user2IdentityId);
      fail("Shouldn't let an attendee move an occurrence they amended out of the space series' calendar");
    } catch (IllegalAccessException e) {
      // Expected
    }
    assertEquals("The amended date must stay in the space calendar",
                 spaceCalendar.getId(),
                 agendaEventService.getEventById(amended.getId()).getCalendarId());

    // The series' creator may still move it, though somebody else amended it
    assertTrue("The series' creator may move a date another user amended",
               agendaEventService.getEventById(amended.getId(), null, user1IdentityId).getAcl().isCanMove());
  }

  /**
   * A space event can go back to a personal calendar (EXO-90149) when the
   * user created it, and when an attendee also manages the space: the
   * attendee right is read first, and must not hide the manager one.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testUpdateEventMoveOutOfSpaceByCreatorOrManagerSucceeds() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());

    Event eventInstance = newEventInstance(start, start.plusHours(1), false);
    eventInstance.setRecurrence(null);
    eventInstance.setCalendarId(spaceCalendar.getId());
    eventInstance.setAllowAttendeeToUpdate(true);

    // 1. The creator moves it into their own calendar
    long creatorEventId = createEvent(eventInstance, user1IdentityId, testuser2Identity).getId();
    Event creatorEvent = agendaEventService.getEventById(creatorEventId, null, user1IdentityId).clone();
    assertTrue("The creator may move the event", creatorEvent.getAcl().isCanMove());
    creatorEvent.setCalendarId(calendar.getId());
    agendaEventService.updateEvent(creatorEvent,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   user1IdentityId);
    assertEquals("The event must have moved to the creator's calendar",
                 calendar.getId(),
                 agendaEventService.getEventById(creatorEventId).getCalendarId());

    // 2. An attendee who manages the space moves it into their own calendar
    long managerEventId = createEvent(eventInstance, user1IdentityId, testuser2Identity).getId();
    spaceService.setManager(space, testuser2Identity.getRemoteId(), true);
    org.exoplatform.agenda.model.Calendar user2Calendar = agendaCalendarService.getOrCreateCalendarByOwnerId(user2IdentityId);
    try {
      Event managerEvent = agendaEventService.getEventById(managerEventId, null, user2IdentityId).clone();
      assertTrue("A space manager attending the event may move it", managerEvent.getAcl().isCanMove());
      agendaEventService.updateEventFields(managerEventId,
                                           getFields("calendarId", String.valueOf(user2Calendar.getId())),
                                           false,
                                           false,
                                           user2IdentityId);
      assertEquals("The event must have moved to the manager's calendar",
                   user2Calendar.getId(),
                   agendaEventService.getEventById(managerEventId).getCalendarId());
    } finally {
      // The moved event must not outlive the test in testuser2's calendar
      agendaCalendarService.deleteCalendarById(user2Calendar.getId());
    }
  }

  /**
   * Legitimate calendar changes through a field patch keep working
   * (EXO-90381): the owner moves an event between their own calendars, a space
   * redactor moves it into the space calendar, and a patch that keeps the
   * event in its calendar needs no right to add events there.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testUpdateEventFieldsLegitimateCalendarChangesSucceed() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());

    Event eventInstance = newEventInstance(start, start.plusHours(1), false);
    eventInstance.setRecurrence(null);
    Event createdEvent = createEvent(eventInstance.clone(), user1IdentityId, testuser1Identity);
    long eventId = createdEvent.getId();

    org.exoplatform.agenda.model.Calendar secondCalendar =
                                                          new org.exoplatform.agenda.model.Calendar(0, user1IdentityId, false, null, null, null, null, null, null);
    secondCalendar.setName("Second calendar");
    secondCalendar = agendaCalendarService.createCalendar(secondCalendar, testuser1Identity.getRemoteId());
    try {
      // 1. Between the owner's own calendars
      agendaEventService.updateEventFields(eventId,
                                           getFields("calendarId", String.valueOf(secondCalendar.getId())),
                                           false,
                                           false,
                                           user1IdentityId);
      assertEquals("The event must have moved to the user's second calendar",
                   secondCalendar.getId(),
                   agendaEventService.getEventById(eventId).getCalendarId());

      // 2. A space redactor into the space calendar
      spaceService.addRedactor(space, testuser1Identity.getRemoteId());
      agendaEventService.updateEventFields(eventId,
                                           getFields("calendarId", String.valueOf(spaceCalendar.getId())),
                                           false,
                                           false,
                                           user1IdentityId);
      assertEquals("The event must have moved to the space calendar",
                   spaceCalendar.getId(),
                   agendaEventService.getEventById(eventId).getCalendarId());

      // 3. Keeping the calendar: no longer a redactor, still the event's creator
      spaceService.addRedactor(space, testuser3Identity.getRemoteId());
      spaceService.removeRedactor(space, testuser1Identity.getRemoteId());
      assertFalse("testuser1 isn't a redactor of the space anymore",
                  agendaEventService.canCreateEvent(spaceCalendar, user1IdentityId));
      Map<String, List<String>> fields = getFields("calendarId", String.valueOf(spaceCalendar.getId()));
      fields.put("summary", Collections.singletonList("Kept in its calendar"));
      agendaEventService.updateEventFields(eventId, fields, false, false, user1IdentityId);
      Event storedEvent = agendaEventService.getEventById(eventId);
      assertEquals(spaceCalendar.getId(), storedEvent.getCalendarId());
      assertEquals("Kept in its calendar", storedEvent.getSummary());
    } finally {
      agendaCalendarService.deleteCalendarById(secondCalendar.getId());
    }
  }

  /**
   * Creating an exceptional occurrence of a recurring event through
   * {@code createEvent} (an event carrying a parent, as the web UI does when a
   * single computed occurrence is edited) requires the right to update that
   * series (EXO-90381): the right to add events to one's own calendar isn't
   * enough, or anyone could remove an occurrence of someone else's series from
   * its owner's views. A parent that doesn't exist is reported as not found,
   * and the creator of the series still creates its occurrences.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateEventOccurrenceRequiresUpdateRightOnSeries() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());

    Event series = createEvent(newEventInstance(start, start.plusHours(1), false), user1IdentityId, testuser1Identity);
    long seriesId = series.getId();
    ZonedDateTime periodStart = start.minusDays(1);
    ZonedDateTime periodEnd = start.plusDays(5);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, periodStart, periodEnd, series.getTimeZoneId(), 0);
    assertTrue("The series must have several occurrences", occurrences.size() > 1);
    Event occurrence = occurrences.get(1);

    org.exoplatform.agenda.model.Calendar user2Calendar = agendaCalendarService.getOrCreateCalendarByOwnerId(user2IdentityId);
    try {
      assertFalse("testuser2 can't update testuser1's series", agendaEventService.canUpdateEvent(series, user2IdentityId));
      assertTrue("testuser2 can add events to his own calendar",
                 agendaEventService.canCreateEvent(user2Calendar, user2IdentityId));

      // 1. Another user, into his own calendar
      try {
        createEvent(newOccurrenceInstance(seriesId, occurrence, user2Calendar.getId()), user2IdentityId);
        fail("Shouldn't allow to create an occurrence of a series the user can't update");
      } catch (IllegalAccessException e) {
        // Expected
      }
      assertEquals("The occurrence must still be in the series",
                   occurrences.size(),
                   agendaEventService.getEventOccurrencesInPeriod(series, periodStart, periodEnd, series.getTimeZoneId(), 0).size());

      // 2. A parent that doesn't exist is reported as not found
      try {
        createEvent(newOccurrenceInstance(Integer.MAX_VALUE, occurrence, user2Calendar.getId()), user2IdentityId);
        fail("Shouldn't allow to create an occurrence of a series that doesn't exist");
      } catch (AgendaException e) {
        assertEquals(AgendaExceptionType.EVENT_NOT_FOUND, e.getAgendaExceptionType());
      }

      // 3. The creator of the series, in its calendar
      Event created = createEvent(newOccurrenceInstance(seriesId, occurrence, calendar.getId()), user1IdentityId);
      assertEquals(seriesId, created.getParentId());
      assertTrue("The creator's occurrence must be listed as an exceptional occurrence",
                 agendaEventService.getExceptionalOccurrenceEvents(seriesId, null, user1IdentityId)
                                   .stream()
                                   .anyMatch(exceptional -> exceptional.getId() == created.getId()));
    } finally {
      agendaCalendarService.deleteCalendarById(user2Calendar.getId());
    }
  }

  /**
   * An attendee the organiser allowed to update the event edits one date of the
   * series, which is filed in the organiser's own calendar (EXO-90382). They
   * may change the whole series, so they may change one date of it: the
   * exceptional occurrence stays in the series' calendar, and the right to add
   * events to that calendar — which an attendee of somebody else's personal
   * calendar never has — is not asked, so the edit is stored.
   * <p>
   * The read-back {@code createEvent} performs before it stores the payload's
   * attendees must not refuse the caller either: at that instant the new row
   * carries no attendee of its own, so a reader asked for the read ACL would be
   * refused access to an event they had just been allowed to create.
   * {@code readCreatedEvent} therefore reads the created row back without
   * asking the read ACL of it a second time (EXO-90408). The two halves are
   * asserted separately: the permission check lets the attendee through, and
   * the call answers with the occurrence instead of refusing it.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateOccurrenceByAttendeeAllowedToUpdateSeries() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());

    Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
    seriesInstance.setAllowAttendeeToUpdate(true);
    Event series = createEvent(seriesInstance, user1IdentityId, testuser2Identity);
    long seriesId = series.getId();
    assertEquals(calendar.getId(), series.getCalendarId());

    assertTrue("testuser2 attends the series and may update it",
               agendaEventService.canUpdateEvent(series, user2IdentityId));
    assertFalse("testuser2 can't add events to testuser1's personal calendar",
                agendaEventService.canCreateEvent(calendar, user2IdentityId));
    assertTrue("The series has no exceptional occurrence yet",
               agendaEventService.getExceptionalOccurrenceEvents(seriesId, null, user1IdentityId).isEmpty());

    ZonedDateTime periodStart = start.minusDays(1);
    ZonedDateTime periodEnd = start.plusDays(5);
    List<Event> occurrences =
                            agendaEventService.getEventOccurrencesInPeriod(series,
                                                                          periodStart,
                                                                          periodEnd,
                                                                          series.getTimeZoneId(),
                                                                          0);
    assertTrue("The series must have several occurrences", occurrences.size() > 1);
    Event occurrence = occurrences.get(1);

    // EXO-90408: the occurrence is answered with, not refused
    Event created = createEvent(newOccurrenceInstance(seriesId, occurrence, calendar.getId()), user2IdentityId);
    assertNotNull("The attendee's occurrence must be returned, not refused", created);
    assertTrue("The returned occurrence must be the stored row", created.getId() > 0);
    assertEquals(seriesId, created.getParentId());
    assertEquals("The returned occurrence stays in the series' calendar", calendar.getId(), created.getCalendarId());

    // And the second read, the one AgendaEventRest.createEvent performs before
    // answering (RestUtils.getEventByIdAndUser -> the gated getEventById), must
    // not refuse either. It does not because the occurrence now carries the
    // series' attendees, so the creator reads it as an attendee of it — dropping
    // the read-back's gate alone would have moved the 401 one frame outwards
    Event reRead = agendaEventService.getEventById(created.getId(), series.getTimeZoneId(), user2IdentityId);
    assertNotNull("The REST layer's own re-read must not refuse the creator either", reRead);
    assertEquals(created.getId(), reRead.getId());

    // What this change buys: the permission check let the attendee through, so
    // their edit of that one date is stored in the organiser's calendar
    List<Event> exceptional = agendaEventService.getExceptionalOccurrenceEvents(seriesId, null, user1IdentityId);
    assertEquals("The attendee's edit of one date must be stored as an exceptional occurrence of the series",
                 1,
                 exceptional.size());
    assertEquals(seriesId, exceptional.get(0).getParentId());
    assertEquals("The occurrence stays in the series' calendar", calendar.getId(), exceptional.get(0).getCalendarId());
  }

  /**
   * The creator of a series in a space calendar edits one date of it after the
   * space got a redactor, which took their right to add events there
   * (EXO-90382). They still update the series, so they still edit one of its
   * dates: the exceptional occurrence stays in the space calendar and asks for
   * no creation right there.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateOccurrenceBySpaceEventCreatorNoLongerRedactor() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());

    Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
    seriesInstance.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(seriesInstance, user1IdentityId, testuser1Identity);
    long seriesId = series.getId();
    assertEquals(spaceCalendar.getId(), series.getCalendarId());

    // A space with a redactor: its other members can no longer add events
    spaceService.addRedactor(space, testuser3Identity.getRemoteId());
    assertFalse("testuser1 isn't a redactor of the space any more",
                agendaEventService.canCreateEvent(spaceCalendar, user1IdentityId));
    assertTrue("testuser1 created the series and still updates it",
               agendaEventService.canUpdateEvent(series, user1IdentityId));

    ZonedDateTime periodStart = start.minusDays(1);
    ZonedDateTime periodEnd = start.plusDays(5);
    List<Event> occurrences =
                            agendaEventService.getEventOccurrencesInPeriod(series,
                                                                          periodStart,
                                                                          periodEnd,
                                                                          series.getTimeZoneId(),
                                                                          0);
    assertTrue("The series must have several occurrences", occurrences.size() > 1);

    Event created =
                  createEvent(newOccurrenceInstance(seriesId, occurrences.get(1), spaceCalendar.getId()), user1IdentityId);
    assertEquals(seriesId, created.getParentId());
    assertEquals("The occurrence stays in the space calendar", spaceCalendar.getId(), created.getCalendarId());
    assertTrue("The creator's occurrence must be listed as an exceptional occurrence of the series",
               agendaEventService.getExceptionalOccurrenceEvents(seriesId, null, user1IdentityId)
                                 .stream()
                                 .anyMatch(exceptional -> exceptional.getId() == created.getId()));
  }

  /**
   * The relaxation of EXO-90382 grants nothing to somebody with no right over
   * the series: a stranger filing an exceptional occurrence into the series'
   * own calendar is refused, and the series keeps every one of its dates. The
   * calendar being the series' is what makes this pin bite — that is the branch
   * which no longer asks for a creation right, so the update right on the
   * series is the only thing left refusing it.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateOccurrenceInTheSeriesCalendarWithoutUpdateRightIsRefused() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user4IdentityId = Long.parseLong(testuser4Identity.getId());

    Event series = createEvent(newEventInstance(start, start.plusHours(1), false), user1IdentityId, testuser1Identity);
    long seriesId = series.getId();

    assertFalse("testuser4 has no right over testuser1's series",
                agendaEventService.canUpdateEvent(series, user4IdentityId));

    ZonedDateTime periodStart = start.minusDays(1);
    ZonedDateTime periodEnd = start.plusDays(5);
    List<Event> occurrences =
                            agendaEventService.getEventOccurrencesInPeriod(series,
                                                                          periodStart,
                                                                          periodEnd,
                                                                          series.getTimeZoneId(),
                                                                          0);
    assertTrue("The series must have several occurrences", occurrences.size() > 1);
    Event occurrence = occurrences.get(1);

    try {
      createEvent(newOccurrenceInstance(seriesId, occurrence, calendar.getId()), user4IdentityId);
      fail("Shouldn't allow a stranger to create an occurrence of a series they can't update");
    } catch (IllegalAccessException e) {
      // Expected
    }
    assertEquals("The occurrence must still be in the series",
                 occurrences.size(),
                 agendaEventService.getEventOccurrencesInPeriod(series,
                                                               periodStart,
                                                               periodEnd,
                                                               series.getTimeZoneId(),
                                                               0)
                                   .size());
  }

  /**
   * Filing an exceptional occurrence into a calendar other than the series' is
   * a creation there, and keeps the creation right EXO-90382 dropped for the
   * same-calendar case: the creator of the series, who may update it, is
   * refused the space calendar they aren't a redactor of, and allowed another
   * calendar of their own.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateOccurrenceInAnotherCalendarStillNeedsCreateRight() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());

    Event series = createEvent(newEventInstance(start, start.plusHours(1), false), user1IdentityId, testuser1Identity);
    long seriesId = series.getId();
    assertEquals(calendar.getId(), series.getCalendarId());

    spaceService.addRedactor(space, testuser3Identity.getRemoteId());
    assertTrue("testuser1 created the series and updates it", agendaEventService.canUpdateEvent(series, user1IdentityId));
    assertFalse("testuser1 isn't a redactor of the space", agendaEventService.canCreateEvent(spaceCalendar, user1IdentityId));

    ZonedDateTime periodStart = start.minusDays(1);
    ZonedDateTime periodEnd = start.plusDays(5);
    List<Event> occurrences =
                            agendaEventService.getEventOccurrencesInPeriod(series,
                                                                          periodStart,
                                                                          periodEnd,
                                                                          series.getTimeZoneId(),
                                                                          0);
    assertTrue("The series must have several occurrences", occurrences.size() > 1);
    Event occurrence = occurrences.get(1);

    // 1. Into a calendar the user can't add events to
    try {
      createEvent(newOccurrenceInstance(seriesId, occurrence, spaceCalendar.getId()), user1IdentityId);
      fail("Shouldn't allow to file an occurrence into a calendar where the user can't create events");
    } catch (IllegalAccessException e) {
      // Expected
    }
    assertTrue("Nothing must have been stored",
               agendaEventService.getExceptionalOccurrenceEvents(seriesId, null, user1IdentityId).isEmpty());

    // 2. Into another calendar of their own, where they may create
    org.exoplatform.agenda.model.Calendar secondCalendar = new org.exoplatform.agenda.model.Calendar(0,
                                                                                                    user1IdentityId,
                                                                                                    false,
                                                                                                    null,
                                                                                                    null,
                                                                                                    null,
                                                                                                    null,
                                                                                                    null,
                                                                                                    null);
    secondCalendar.setName("Second calendar");
    secondCalendar = agendaCalendarService.createCalendar(secondCalendar, testuser1Identity.getRemoteId());
    try {
      assertTrue("testuser1 may add events to his own second calendar",
                 agendaEventService.canCreateEvent(secondCalendar, user1IdentityId));
      Event created = createEvent(newOccurrenceInstance(seriesId, occurrence, secondCalendar.getId()), user1IdentityId);
      assertEquals(seriesId, created.getParentId());
      assertEquals(secondCalendar.getId(), created.getCalendarId());
    } finally {
      agendaCalendarService.deleteCalendarById(secondCalendar.getId());
    }
  }

  /**
   * A date of a series filed alone into another calendar of its organiser's
   * keeps the answers its attendees had there, as one saved in the series'
   * calendar: its row is the series' copy at that date, which the save moves.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateOccurrenceInAnotherCalendarKeepsTheAnswers() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user3IdentityId = Long.parseLong(testuser3Identity.getId());

    Event series = createEvent(newEventInstance(start, start.plusHours(1), false),
                               user1IdentityId,
                               testuser1Identity,
                               testuser2Identity,
                               testuser3Identity);
    long seriesId = series.getId();
    agendaEventAttendeeService.sendEventResponse(seriesId, user3IdentityId, EventAttendeeResponse.DECLINED);
    Event occurrence = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                     start.minusDays(1),
                                                                     start.plusDays(5),
                                                                     series.getTimeZoneId(),
                                                                     0)
                                         .get(1);
    org.exoplatform.agenda.model.Calendar secondCalendar = new org.exoplatform.agenda.model.Calendar(0,
                                                                                                    user1IdentityId,
                                                                                                    false,
                                                                                                    null,
                                                                                                    null,
                                                                                                    null,
                                                                                                    null,
                                                                                                    null,
                                                                                                    null);
    secondCalendar.setName("Second calendar");
    secondCalendar = agendaCalendarService.createCalendar(secondCalendar, testuser1Identity.getRemoteId());
    try {
      Event created = createEvent(newOccurrenceInstance(seriesId, occurrence, secondCalendar.getId()),
                                  user1IdentityId,
                                  testuser1Identity,
                                  testuser2Identity,
                                  testuser3Identity);

      assertEquals(secondCalendar.getId(), agendaEventService.getEventById(created.getId()).getCalendarId());
      assertEquals(EventAttendeeResponse.DECLINED,
                   agendaEventAttendeeService.getEventAttendees(created.getId())
                                             .getEventAttendee(user3IdentityId, null)
                                             .getResponse());
    } finally {
      agendaCalendarService.deleteCalendarById(secondCalendar.getId());
    }
  }

  /**
   * One date of a series saved alone is written by the right its user holds
   * on that date: an attendee allowed to update the series who attends from
   * a later date only, as a member who answered from it once the space they
   * attended through was removed, may save that later date alone, not an
   * earlier one, which keeps no row of its own.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateOccurrenceBeforeTheAttendeeAttendsIsRefused() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user3IdentityId = Long.parseLong(testuser3Identity.getId());

    Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
    seriesInstance.setCalendarId(spaceCalendar.getId());
    seriesInstance.setAllowAttendeeToUpdate(true);
    Event series = createEvent(seriesInstance, user1IdentityId, testuser1Identity, testuser2Identity, testuser3Identity);
    long seriesId = series.getId();
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                             start.minusDays(1),
                                                                             start.plusDays(5),
                                                                             series.getTimeZoneId(),
                                                                             0);
    ZonedDateTime firstDate = occurrences.get(0).getOccurrence().getId();
    ZonedDateTime secondDate = occurrences.get(1).getOccurrence().getId();
    // Attends from the second date only
    agendaEventAttendeeService.sendUpcomingEventResponse(seriesId, secondDate, user3IdentityId, EventAttendeeResponse.ACCEPTED);
    AgendaEventAttendeeStorage attendeeStorage = container.getComponentInstanceOfType(AgendaEventAttendeeStorage.class);
    for (EventAttendee row : agendaEventAttendeeService.getEventAttendees(seriesId).getEventAttendees(user3IdentityId)) {
      if (row.getFromOccurrenceId() == null) {
        attendeeStorage.removeEventAttendee(row.getId());
      }
    }
    assertNull(agendaEventAttendeeService.getEventAttendees(seriesId).getEventAttendee(user3IdentityId, firstDate));
    assertTrue("The attendee must be allowed to update the series",
               agendaEventService.getEventById(seriesId, null, user3IdentityId).getAcl().isCanEdit());

    Event earlierDate = newOccurrenceInstance(seriesId, occurrences.get(0), spaceCalendar.getId());
    earlierDate.setSummary("Renamed");
    assertThrows(IllegalAccessException.class,
                 () -> agendaEventService.createEvent(earlierDate,
                                                      Collections.emptyList(),
                                                      null,
                                                      null,
                                                      null,
                                                      null,
                                                      false,
                                                      user3IdentityId));
    assertNull("A refused date must keep no row of its own",
               agendaEventService.getExceptionalOccurrenceEvent(seriesId, firstDate));

    Event laterDate = newOccurrenceInstance(seriesId, occurrences.get(1), spaceCalendar.getId());
    laterDate.setSummary("Renamed");
    long savedId = agendaEventService.createEvent(laterDate,
                                                  Collections.emptyList(),
                                                  null,
                                                  null,
                                                  null,
                                                  null,
                                                  false,
                                                  user3IdentityId)
                                     .getId();
    Event saved = agendaEventService.getEventById(savedId);
    assertEquals("Renamed", saved.getSummary());
    assertEquals(user1IdentityId, saved.getCreatorId());
    assertEquals(EventAttendeeResponse.ACCEPTED,
                 agendaEventAttendeeService.getEventAttendees(savedId).getEventAttendee(user3IdentityId, null).getResponse());
  }

  /**
   * One date of a series with no row of its own cancelled alone, as "delete
   * only this event" posts it, by an attendee allowed to update the series:
   * the date's row is the series' copy, cancelled, which keeps the series'
   * creator and the date's answers, and the series no longer gives that date
   * while it keeps the others.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCancelOccurrenceWithoutItsRowKeepsItsAnswers() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());
    long user3IdentityId = Long.parseLong(testuser3Identity.getId());

    Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
    seriesInstance.setAllowAttendeeToUpdate(true);
    Event series = createEvent(seriesInstance, user1IdentityId, testuser1Identity, testuser2Identity, testuser3Identity);
    long seriesId = series.getId();
    agendaEventAttendeeService.sendEventResponse(seriesId, user3IdentityId, EventAttendeeResponse.DECLINED);
    List<Event> before = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                        start.minusDays(1),
                                                                        start.plusDays(5),
                                                                        series.getTimeZoneId(),
                                                                        0);
    ZonedDateTime cancelledDate = before.get(1).getOccurrence().getId();
    assertNull(agendaEventService.getExceptionalOccurrenceEvent(seriesId, cancelledDate));

    Event toCancel = newOccurrenceInstance(seriesId, before.get(1), series.getCalendarId());
    toCancel.setStatus(EventStatus.CANCELLED);
    long cancelledId = createEvent(toCancel, user2IdentityId, testuser1Identity, testuser2Identity, testuser3Identity).getId();

    Event cancelled = agendaEventService.getEventById(cancelledId);
    assertEquals(EventStatus.CANCELLED, cancelled.getStatus());
    assertEquals(user1IdentityId, cancelled.getCreatorId());
    assertEquals(cancelledId, agendaEventService.getExceptionalOccurrenceEvent(seriesId, cancelledDate).getId());
    assertEquals(EventAttendeeResponse.DECLINED,
                 agendaEventAttendeeService.getEventAttendees(cancelledId).getEventAttendee(user3IdentityId, null).getResponse());
    List<Event> after = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                       start.minusDays(1),
                                                                       start.plusDays(5),
                                                                       series.getTimeZoneId(),
                                                                       0);
    assertEquals(before.size() - 1, after.size());
    assertTrue("The cancelled date must be gone",
               after.stream().noneMatch(occurrence -> occurrence.getOccurrence() != null
                   && occurrence.getOccurrence().getId().toInstant().equals(cancelledDate.toInstant())));
  }

  /**
   * Naming a parent is not the same as amending one date of it, and only the
   * second relaxes the creation right.
   * <p>
   * The attacker here is the strongest one the relaxed branch admits: an
   * attendee the organiser allowed to update <b>one plain, non-repeating</b>
   * event of their personal calendar. That grant gives {@code canUpdateEvent}
   * on that event — {@code writeRightOf}'s attendee branch asks for no calendar
   * access at all — while {@code canCreateEvent} on the organiser's calendar
   * stays false. They then post an event that is <b>not</b> an occurrence: no
   * occurrence identifier, its own recurrence, its own summary and dates,
   * naming that event as parent and that calendar as destination. Without the
   * {@code isExceptionalOccurrenceOf} guard the write is accepted and a whole
   * new series appears in the organiser's calendar, expanded over its own
   * dates.
   * <p>
   * Two assertions, and the second is the one that bites: the call is refused,
   * and nothing of the attacker's lands in the organiser's calendar. Asserting
   * the refusal alone would not do — the guard's job is to stop the write, and
   * only the organiser's calendar can say whether it did. (Until EXO-90408 the
   * refusal assertion was worse than weak: the read-back threw the very same
   * exception type <b>after</b> a successful write, so it passed on the
   * mutant.)
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateNonOccurrenceNamingAParentStillNeedsCreateRight() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user4IdentityId = Long.parseLong(testuser4Identity.getId());

    Event hostInstance = newEventInstance(start, start.plusHours(1), false);
    hostInstance.setRecurrence(null);
    hostInstance.setAllowAttendeeToUpdate(true);
    Event host = createEvent(hostInstance, user1IdentityId, testuser4Identity);
    assertEquals(calendar.getId(), host.getCalendarId());
    assertNull("The host event is deliberately not a series", agendaEventService.getEventById(host.getId()).getRecurrence());
    assertTrue("testuser4 may update the event they were invited to",
               agendaEventService.canUpdateEvent(agendaEventService.getEventById(host.getId()), user4IdentityId));
    assertFalse("testuser4 can't add events to testuser1's personal calendar",
                agendaEventService.canCreateEvent(calendar, user4IdentityId));

    Event payload = newEventInstance(start.plusDays(10), start.plusDays(10).plusHours(1), false);
    payload.setId(0);
    payload.setParentId(host.getId());
    payload.setCalendarId(calendar.getId());
    payload.setOccurrence(null);
    payload.setSummary("Injected by an attendee");
    assertNotNull("The payload carries a recurrence of its own", payload.getRecurrence());

    try {
      createEvent(payload, user4IdentityId);
      fail("Shouldn't let an attendee file an arbitrary event into a calendar they can't create in");
    } catch (IllegalAccessException e) {
      // Expected
    }

    List<Event> owned = agendaEventService.getEvents(new EventFilter(Collections.singletonList(user1IdentityId),
                                                                     start.minusDays(1),
                                                                     start.plusDays(30)),
                                                     ZoneOffset.UTC,
                                                     user1IdentityId);
    assertTrue("Nothing of the attendee's must land in the organiser's calendar",
               owned.stream().noneMatch(event -> "Injected by an attendee".equals(event.getSummary())));
  }

  /**
   * An exceptional occurrence created with no attendee in the payload takes the
   * ones its series carries for that date (EXO-90408), with their answers.
   * <p>
   * This is the invariant {@code saveEventExceptionalOccurrence} already keeps
   * when it detaches a date of a series: an occurrence is the series on one
   * day, so the people invited to the series are invited to it. Without it the
   * row is an orphan — no attendee, hence absent from every attendee-keyed
   * listing, while the series' own expansion drops that date because an
   * exceptional occurrence exists for it. The row is that detachment itself,
   * which the save then changes as it changes a date that already has one: at
   * the series' dates, nobody's answer starts over.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateOccurrenceWithoutAttendeesTakesTheSeriesAttendees() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());
    long user3IdentityId = Long.parseLong(testuser3Identity.getId());

    Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
    seriesInstance.setAllowAttendeeToUpdate(true);
    Event series = createEvent(seriesInstance, user1IdentityId, testuser1Identity, testuser2Identity, testuser3Identity);
    long seriesId = series.getId();

    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                            start.minusDays(1),
                                                                            start.plusDays(5),
                                                                            series.getTimeZoneId(),
                                                                            0);
    assertTrue("The series must have several occurrences", occurrences.size() > 1);
    agendaEventAttendeeService.sendEventResponse(seriesId, user3IdentityId, EventAttendeeResponse.DECLINED);
    ZonedDateTime occurrenceId = occurrences.get(1).getOccurrence().getId();
    Map<Long, EventAttendeeResponse> answersBefore = new HashMap<>();
    for (long identityId : new long[] { user1IdentityId, user2IdentityId, user3IdentityId }) {
      answersBefore.put(identityId, agendaEventAttendeeService.getEventResponse(seriesId, occurrenceId, identityId));
    }
    assertEquals(EventAttendeeResponse.DECLINED, answersBefore.get(user3IdentityId));

    // The payload names nobody: the web UI sends the occurrence it read, but a
    // client that sends only the dates is just as legitimate
    Event created = createEvent(newOccurrenceInstance(seriesId, occurrences.get(1), calendar.getId()), user2IdentityId);
    assertNotNull(created);

    List<Long> inherited = agendaEventAttendeeService.getEventAttendees(created.getId())
                                                     .getEventAttendees()
                                                     .stream()
                                                     .map(EventAttendee::getIdentityId)
                                                     .sorted()
                                                     .toList();
    assertEquals("The occurrence must carry the series' attendees",
                 Arrays.asList(user1IdentityId, user2IdentityId, user3IdentityId).stream().sorted().toList(),
                 inherited);

    // And the state those copies end in, which no listener of the save starts
    // over: every attendee keeps the answer they had on that date, the one
    // who made the edit included
    List<EventAttendee> rows = agendaEventAttendeeService.getEventAttendees(created.getId()).getEventAttendees();
    for (EventAttendee row : rows) {
      assertEquals("Attendee " + row.getIdentityId() + " keeps their answer on that date",
                   answersBefore.get(row.getIdentityId()),
                   row.getResponse());
    }
  }

  /**
   * One date of a series saved on its own for the first time, by an attendee
   * allowed to update the series who did not create it, keeps the answers its
   * attendees had there and takes none from the payload (EXO-87952): an
   * answer posted for an attendee already listed is the stored one's, and an
   * attendee the save adds is asked, whatever answer the payload gives them.
   * The date keeps the series' creator, the save changing the series' copy at
   * that date.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateOccurrenceKeepsTheAnswersAndTakesNoneFromThePayload() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());
    long user3IdentityId = Long.parseLong(testuser3Identity.getId());
    long user4IdentityId = Long.parseLong(testuser4Identity.getId());

    Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
    seriesInstance.setAllowAttendeeToUpdate(true);
    Event series = createEvent(seriesInstance, user1IdentityId, testuser1Identity, testuser2Identity, testuser3Identity);
    long seriesId = series.getId();
    agendaEventAttendeeService.sendEventResponse(seriesId, user3IdentityId, EventAttendeeResponse.DECLINED);
    Event occurrence = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                     start.minusDays(1),
                                                                     start.plusDays(5),
                                                                     series.getTimeZoneId(),
                                                                     0)
                                         .get(1);
    ZonedDateTime occurrenceId = occurrence.getOccurrence().getId();
    EventAttendeeResponse organiserAnswer = agendaEventAttendeeService.getEventResponse(seriesId, occurrenceId, user1IdentityId);
    EventAttendeeResponse editorAnswer = agendaEventAttendeeService.getEventResponse(seriesId, occurrenceId, user2IdentityId);

    Event date = newOccurrenceInstance(seriesId, occurrence, calendar.getId());
    date.setSummary("A title of its own");
    List<EventAttendee> posted = Arrays.asList(new EventAttendee(0, user1IdentityId, EventAttendeeResponse.DECLINED),
                                               new EventAttendee(0, user2IdentityId, EventAttendeeResponse.ACCEPTED),
                                               new EventAttendee(0, user3IdentityId, EventAttendeeResponse.ACCEPTED),
                                               new EventAttendee(0, user4IdentityId, EventAttendeeResponse.ACCEPTED));
    Event created = agendaEventService.createEvent(date, posted, null, null, null, null, false, user2IdentityId);

    Event stored = agendaEventService.getEventById(created.getId());
    assertEquals("A title of its own", stored.getSummary());
    assertEquals("The date keeps the series' creator", user1IdentityId, stored.getCreatorId());
    EventAttendeeList attendees = agendaEventAttendeeService.getEventAttendees(created.getId());
    assertEquals(organiserAnswer, attendees.getEventAttendee(user1IdentityId, null).getResponse());
    assertEquals(editorAnswer, attendees.getEventAttendee(user2IdentityId, null).getResponse());
    assertEquals(EventAttendeeResponse.DECLINED, attendees.getEventAttendee(user3IdentityId, null).getResponse());
    assertEquals("An attendee the save adds is asked",
                 EventAttendeeResponse.NEEDS_ACTION,
                 attendees.getEventAttendee(user4IdentityId, null).getResponse());
  }

  /**
   * One date of a series saved on its own for the first time at other times
   * asks every other attendee again, as a date that already has its row does
   * when its times change, and the attendee who moved it is on it.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateOccurrenceAtOtherTimesAsksTheOtherAttendeesAgain() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());
    long user3IdentityId = Long.parseLong(testuser3Identity.getId());

    Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
    seriesInstance.setAllowAttendeeToUpdate(true);
    Event series = createEvent(seriesInstance, user1IdentityId, testuser1Identity, testuser2Identity, testuser3Identity);
    long seriesId = series.getId();
    agendaEventAttendeeService.sendEventResponse(seriesId, user3IdentityId, EventAttendeeResponse.ACCEPTED);
    Event occurrence = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                     start.minusDays(1),
                                                                     start.plusDays(5),
                                                                     series.getTimeZoneId(),
                                                                     0)
                                         .get(1);

    Event date = newOccurrenceInstance(seriesId, occurrence, calendar.getId());
    date.setStart(occurrence.getStart().plusHours(2));
    date.setEnd(occurrence.getEnd().plusHours(2));
    Event created = createEvent(date, user2IdentityId, testuser1Identity, testuser2Identity, testuser3Identity);

    EventAttendeeList attendees = agendaEventAttendeeService.getEventAttendees(created.getId());
    assertEquals(EventAttendeeResponse.ACCEPTED, attendees.getEventAttendee(user2IdentityId, null).getResponse());
    assertEquals(EventAttendeeResponse.NEEDS_ACTION, attendees.getEventAttendee(user1IdentityId, null).getResponse());
    assertEquals(EventAttendeeResponse.NEEDS_ACTION, attendees.getEventAttendee(user3IdentityId, null).getResponse());
    assertTrue(agendaEventService.getEventById(created.getId()).getOccurrence().isDatesModified());
  }

  /**
   * Editing one date of a series does not take that date out of anybody's
   * calendar (EXO-90408).
   * <p>
   * {@code AgendaEvent.getExceptionalOccurenceIdsByPeriod} matches an
   * exceptional occurrence on its parent alone, so the moment one exists for a
   * date, {@code filterExceptionalEvents} removes that date from the series'
   * expansion — for every reader, the organiser included. What replaces it is
   * the exceptional row itself, and a personal agenda reads by attendee: a row
   * with no attendee replaces nothing and the date simply disappears.
   * <p>
   * The pin therefore asserts through the listing path, for all three readers:
   * the organiser who owns the calendar, the attendee who made the edit, and
   * the other invitee who did nothing. Each must find exactly one event on that
   * date, and it must be the exceptional row.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateOccurrenceKeepsTheDateInEveryAttendeesListing() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());
    long user3IdentityId = Long.parseLong(testuser3Identity.getId());

    Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
    seriesInstance.setAllowAttendeeToUpdate(true);
    Event series = createEvent(seriesInstance, user1IdentityId, testuser1Identity, testuser2Identity, testuser3Identity);
    long seriesId = series.getId();

    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                            start.minusDays(1),
                                                                            start.plusDays(5),
                                                                            series.getTimeZoneId(),
                                                                            0);
    assertTrue("The series must have several occurrences", occurrences.size() > 1);
    Event occurrence = occurrences.get(1);

    // Everyone sees that date before the edit
    for (long readerId : new long[] { user1IdentityId, user2IdentityId, user3IdentityId }) {
      assertEquals("The date must be in the listing of " + readerId + " before the edit",
                   1,
                   listOnDayOf(occurrence, readerId).size());
    }

    Event created = createEvent(newOccurrenceInstance(seriesId, occurrence, calendar.getId()), user2IdentityId);
    assertNotNull(created);

    for (long readerId : new long[] { user1IdentityId, user2IdentityId, user3IdentityId }) {
      List<Event> onThatDay = listOnDayOf(occurrence, readerId);
      assertEquals("The date must still be in the listing of " + readerId + " after the edit", 1, onThatDay.size());
      assertEquals("And it must be the exceptional occurrence", created.getId(), onThatDay.get(0).getId());
    }
  }

  /**
   * An exceptional occurrence whose payload names attendees keeps exactly
   * those, and takes none from its series (EXO-90408).
   * <p>
   * The series is the fallback for a payload that names nobody; it never
   * overrides or completes one that does. Dropping somebody from one date of a
   * series is a legitimate edit, and the seeding must not undo it.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateOccurrenceWithAttendeesKeepsExactlyThose() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user3IdentityId = Long.parseLong(testuser3Identity.getId());

    Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
    Event series = createEvent(seriesInstance, user1IdentityId, testuser1Identity, testuser2Identity, testuser3Identity);
    long seriesId = series.getId();

    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                            start.minusDays(1),
                                                                            start.plusDays(5),
                                                                            series.getTimeZoneId(),
                                                                            0);
    assertTrue("The series must have several occurrences", occurrences.size() > 1);

    // The organiser drops everyone but testuser3 from that one date
    Event created = createEvent(newOccurrenceInstance(seriesId, occurrences.get(1), calendar.getId()),
                                user1IdentityId,
                                testuser3Identity);
    assertNotNull(created);

    List<Long> attendeeIds = agendaEventAttendeeService.getEventAttendees(created.getId())
                                                       .getEventAttendees()
                                                       .stream()
                                                       .map(EventAttendee::getIdentityId)
                                                       .toList();
    assertEquals("Only the attendee the payload names may be on the occurrence",
                 Collections.singletonList(user3IdentityId),
                 attendeeIds);
  }

  /**
   * An event that is not an exceptional occurrence is left exactly as it was
   * (EXO-90408): neither an ordinary event created with no attendee, nor an
   * event that merely names a parent without amending one of its dates, takes
   * an attendee from anywhere.
   * <p>
   * An event with nobody on it is a legitimate event — a note to self in one's
   * own calendar — and the second case is the one the
   * {@code isExceptionalOccurrenceOf} guard of EXO-90382 already separates on
   * the permission side: naming a parent is not amending one date of it, on
   * this side either.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateNonOccurrenceTakesNoAttendeeFromAnywhere() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());

    // 1. An ordinary event, nobody invited
    Event alone = createEvent(newEventInstance(start, start.plusHours(1), false), user1IdentityId);
    assertTrue("An ordinary event created with no attendee must keep none",
               agendaEventAttendeeService.getEventAttendees(alone.getId()).getEventAttendees().isEmpty());

    // 2. An event naming a series as parent, but carrying no occurrence
    // identifier: it is not an amendment of one of its dates
    Event series = createEvent(newEventInstance(start, start.plusHours(1), false),
                               user1IdentityId,
                               testuser2Identity,
                               testuser3Identity);
    Event payload = newEventInstance(start.plusDays(10), start.plusDays(10).plusHours(1), false);
    payload.setId(0);
    payload.setParentId(series.getId());
    payload.setCalendarId(calendar.getId());
    payload.setOccurrence(null);
    Event child = createEvent(payload, user1IdentityId);
    assertTrue("Naming a parent must not take the parent's attendees",
               agendaEventAttendeeService.getEventAttendees(child.getId()).getEventAttendees().isEmpty());

    // 3. An event naming a NON-REPEATING event as parent, and carrying an
    // occurrence identifier: there is no such thing as one date of it, so the
    // same guard that refuses the relaxed permission branch refuses the
    // seeding, which relies on that guard rather than on a weaker check of its
    // own (a parent and an identifier, without requiring a series)
    Event plainInstance = newEventInstance(start.plusDays(20), start.plusDays(20).plusHours(1), false);
    plainInstance.setRecurrence(null);
    Event plain = createEvent(plainInstance, user1IdentityId, testuser2Identity, testuser3Identity);
    assertNull("The parent of this case must not be a series", plain.getRecurrence());
    assertFalse("and it must have attendees to take, or the case proves nothing",
                agendaEventAttendeeService.getEventAttendees(plain.getId()).getEventAttendees().isEmpty());

    Event onAPlainParent = newEventInstance(start.plusDays(21), start.plusDays(21).plusHours(1), false);
    onAPlainParent.setId(0);
    onAPlainParent.setParentId(plain.getId());
    onAPlainParent.setCalendarId(calendar.getId());
    onAPlainParent.setOccurrence(new EventOccurrence(start.plusDays(21)));
    Event notAnOccurrence = createEvent(onAPlainParent, user1IdentityId);
    assertTrue("One date of a non-repeating event does not exist, so nothing is inherited",
               agendaEventAttendeeService.getEventAttendees(notAnOccurrence.getId()).getEventAttendees().isEmpty());
  }

  /**
   * Naming a date the series does not have is not amending one of its dates
   * either.
   * <p>
   * Without the date check the relaxed branch would be entered on the payload's
   * <i>shape</i> alone —
   * a parent with a recurrence, and any non-null occurrence identifier. Both
   * come from the client, and {@code createEvent} stores the payload's own
   * start, end and summary verbatim instead of deriving them from the
   * identifier as {@code createEventExceptionalOccurrence} does. So an
   * attendee the organiser allowed to update the series, who may not add
   * events to the organiser's calendar at all, could post an arbitrary event
   * at an arbitrary date into it by naming the series as parent and any
   * instant as the date it amends — as often as they liked, since nothing
   * rejects a second row for the same identifier either.
   * <p>
   * Two things make such a row worse than a stray one, and both are asserted here: an
   * identifier outside the series strips no date from the series in exchange
   * ({@code getExceptionalOccurenceIdsByPeriod} matches on a window the row is
   * not in), so the injection is purely additive; and EXO-90408's seeding puts
   * every invitee of the series on it, so it lands in their personal agendas
   * too.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateOccurrenceAtADateTheSeriesDoesNotHaveStillNeedsCreateRight() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());
    long user3IdentityId = Long.parseLong(testuser3Identity.getId());

    Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
    seriesInstance.setAllowAttendeeToUpdate(true);
    Event series = createEvent(seriesInstance, user1IdentityId, testuser1Identity, testuser2Identity, testuser3Identity);
    long seriesId = series.getId();

    assertTrue("testuser2 attends the series and may update it",
               agendaEventService.canUpdateEvent(series, user2IdentityId));
    assertFalse("testuser2 can't add events to testuser1's personal calendar",
                agendaEventService.canCreateEvent(calendar, user2IdentityId));

    // A date the series never has: it ends two days after it starts
    ZonedDateTime farAway = start.plusDays(400);
    Event payload = newEventInstance(farAway, farAway.plusHours(1), false);
    payload.setId(0);
    payload.setParentId(seriesId);
    payload.setCalendarId(calendar.getId());
    payload.setRecurrence(null);
    payload.setOccurrence(new EventOccurrence(farAway));
    payload.setSummary("INJECTED");

    boolean refused = false;
    try {
      createEvent(payload, user2IdentityId);
    } catch (IllegalAccessException e) {
      refused = true;
      assertTrue("and be refused for the same reason an ordinary event would be: " + e.getMessage(),
                 e.getMessage().contains("can't create an event in calendar"));
    }

    // The effect is asserted first and unconditionally: a refusal assertion
    // alone cannot tell a refusal from a refusal after a successful write, and
    // it is the write that matters here
    for (long readerId : new long[] { user1IdentityId, user2IdentityId, user3IdentityId }) {
      EventFilter filter = new EventFilter(readerId, null, null, farAway.minusHours(2), farAway.plusHours(3), 0);
      assertTrue("Nothing of the attendee's must land in the calendar of " + readerId,
                 agendaEventService.getEvents(filter, ZoneOffset.UTC, readerId).isEmpty());
    }
    assertTrue("and the series must have gained no exceptional occurrence",
               agendaEventService.getExceptionalOccurrenceEvents(seriesId, null, user1IdentityId).isEmpty());
    assertTrue("An event at a date the series does not have must ask for the creation right", refused);
  }

  /**
   * An identifier on a date the series has, at another time of day, is still
   * an amendment of that date.
   * <p>
   * The date check matches on the date, not on the instant, and this is the
   * half of it that a match on the instant alone would refuse. It is not a
   * looseness: it is the granularity the rest of the machinery already works
   * at — {@code getExceptionalOccurrenceEvent} finds a date's row by the date
   * it designates, and {@code filterExceptionalEvents} matches on the UTC date
   * before anything else — which is why such a row still replaces the computed
   * occurrence rather than being added beside it, asserted here through the
   * organiser's own listing. {@code isSameOccurrenceDate} names the case: an
   * identifier computed by the previous algorithm.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateOccurrenceAtAnotherTimeOfTheSameDateIsStillThatDate() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());

    Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
    seriesInstance.setAllowAttendeeToUpdate(true);
    Event series = createEvent(seriesInstance, user1IdentityId, testuser1Identity, testuser2Identity);
    long seriesId = series.getId();

    assertFalse("testuser2 can't add events to testuser1's personal calendar",
                agendaEventService.canCreateEvent(calendar, user2IdentityId));

    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                            start.minusDays(1),
                                                                            start.plusDays(5),
                                                                            series.getTimeZoneId(),
                                                                            0);
    assertTrue("The series must have several occurrences", occurrences.size() > 1);
    Event occurrence = occurrences.get(1);

    ZonedDateTime exact = occurrence.getOccurrence().getId().withZoneSameInstant(ZoneOffset.UTC);
    ZonedDateTime sameDayOtherTime = exact.toLocalDate().atStartOfDay(ZoneOffset.UTC).plusHours(11);
    assertNotEquals("The two identifiers must differ as instants, or the pin proves nothing", exact, sameDayOtherTime);
    assertEquals("and name the same UTC date", exact.toLocalDate(), sameDayOtherTime.toLocalDate());

    Event payload = newOccurrenceInstance(seriesId, occurrence, calendar.getId());
    payload.setOccurrence(new EventOccurrence(sameDayOtherTime));
    Event created = createEvent(payload, user2IdentityId);
    assertNotNull("An identifier on that date at another time must still amend that date", created);

    // And it replaces the computed date rather than being added beside it
    List<Event> onThatDay = listOnDayOf(occurrence, user1IdentityId);
    assertEquals("The organiser must still see exactly one event on that date", 1, onThatDay.size());
    assertEquals("and it must be the amendment", created.getId(), onThatDay.get(0).getId());
  }

  /**
   * Amending one date of a series is a thing there is one of.
   * <p>
   * Nothing on the {@code createEvent} path deduplicates an exceptional
   * occurrence — {@code saveEventExceptionalOccurrence} is the path that looks
   * for an existing row first — so without a guard the relaxed branch is
   * re-entered for the same date as often as the caller likes, each call adding
   * another row to a calendar they may not write to. The first amendment is
   * the grant; the second asks for the creation right like any other creation
   * there.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testCreateSecondOccurrenceForTheSameDateStillNeedsCreateRight() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    long user2IdentityId = Long.parseLong(testuser2Identity.getId());

    Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
    seriesInstance.setAllowAttendeeToUpdate(true);
    Event series = createEvent(seriesInstance, user1IdentityId, testuser1Identity, testuser2Identity);
    long seriesId = series.getId();

    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                            start.minusDays(1),
                                                                            start.plusDays(5),
                                                                            series.getTimeZoneId(),
                                                                            0);
    assertTrue("The series must have several occurrences", occurrences.size() > 1);
    Event occurrence = occurrences.get(1);

    // The first amendment of a date is allowed
    assertNotNull(createEvent(newOccurrenceInstance(seriesId, occurrence, calendar.getId()), user2IdentityId));

    boolean refused = false;
    try {
      createEvent(newOccurrenceInstance(seriesId, occurrence, calendar.getId()), user2IdentityId);
    } catch (IllegalAccessException e) {
      refused = true;
      assertTrue("and be refused for the same reason an ordinary event would be: " + e.getMessage(),
                 e.getMessage().contains("can't create an event in calendar"));
    }

    assertEquals("The series must carry exactly one exceptional occurrence for that date",
                 1,
                 agendaEventService.getExceptionalOccurrenceEvents(seriesId, null, user1IdentityId).size());
    assertTrue("A second amendment of the same date must ask for the creation right", refused);
  }

  /**
   * Reads one reader's agenda over the day of a computed occurrence, the way a
   * personal agenda reads it: by attendee, over a window around that
   * occurrence.
   *
   * @param occurrence the computed occurrence whose day is read
   * @param readerIdentityId identity identifier of the reader
   * @return the events that reader sees on that day
   * @throws Exception when the listing call fails
   */
  private List<Event> listOnDayOf(Event occurrence, long readerIdentityId) throws Exception {
    EventFilter eventFilter = new EventFilter(readerIdentityId,
                                              null,
                                              null,
                                              occurrence.getStart().minusHours(2),
                                              occurrence.getEnd().plusHours(2),
                                              0);
    return agendaEventService.getEvents(eventFilter, ZoneOffset.UTC, readerIdentityId);
  }

  /**
   * Builds the payload the web UI sends when a single computed occurrence of a
   * series is edited: no identifier, the series as parent, the occurrence
   * identifier and dates, and no recurrence.
   *
   * @param parentId the identifier of the series
   * @param occurrence the computed occurrence being edited
   * @param calendarId the calendar the occurrence is filed into
   * @return the event to pass to {@code createEvent}
   */
  private Event newOccurrenceInstance(long parentId, Event occurrence, long calendarId) {
    Event event = occurrence.clone();
    event.setId(0);
    event.setParentId(parentId);
    event.setCalendarId(calendarId);
    event.setRecurrence(null);
    event.setOccurrence(new EventOccurrence(occurrence.getOccurrence().getId()));
    return event;
  }

  /**
   * A date of a timed series detached on its own, as when somebody answers it
   * alone, starts when its series gives it: on its own day in the series'
   * zone where the series' local start falls on another UTC day, east or west
   * of UTC, on a day its zone's offset changes at the series' time, the hour
   * it repeats or the hour it skips, and at its own time on a series with
   * several dates a day. Its row is the series' copy at that date, unmarked,
   * which a second detachment finds again, and which a change of its series
   * leaves at that date.
   *
   * @throws Exception when a service call fails unexpectedly
   */
  @Test
  public void testSaveExceptionalOccurrenceStartsWhenItsSeriesGivesIt() throws Exception { // NOSONAR
    long user1IdentityId = Long.parseLong(testuser1Identity.getId());
    LocalDate day = LocalDate.now().plusDays(60);
    ZoneId newYork = ZoneId.of("America/New_York");
    List<ZonedDateTime> starts = List.of(day.atTime(8, 30).atZone(ZoneId.of("Asia/Tokyo")),
                                         day.atTime(20, 30).atZone(newYork),
                                         // The second date on the night the clocks go back, then forward
                                         LocalDate.of(2026, 10, 31).atTime(1, 30).atZone(newYork),
                                         LocalDate.of(2027, 3, 13).atTime(2, 30).atZone(newYork),
                                         day.atTime(9, 0).atZone(ZoneOffset.UTC));
    for (ZonedDateTime start : starts) {
      Event seriesInstance = newEventInstance(start, start.plusHours(1), false);
      seriesInstance.setTimeZoneId(start.getZone());
      if (ZoneOffset.UTC.equals(start.getZone())) {
        seriesInstance.getRecurrence().setFrequency(EventRecurrenceFrequency.HOURLY);
        seriesInstance.getRecurrence().setUntil(null);
        seriesInstance.getRecurrence().setCount(4);
      }
      Event series = createEvent(seriesInstance, user1IdentityId, testuser2Identity);
      Event secondDate = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                        start.minusDays(1),
                                                                        start.plusDays(5),
                                                                        series.getTimeZoneId(),
                                                                        0)
                                           .get(1);

      // Answered alone, the date gets its row, which carries that answer
      agendaEventAttendeeService.sendEventResponse(series.getId(),
                                                   secondDate.getOccurrence().getId(),
                                                   Long.parseLong(testuser2Identity.getId()),
                                                   EventAttendeeResponse.DECLINED,
                                                   true);
      Event row = agendaEventService.getExceptionalOccurrenceEvent(series.getId(), secondDate.getOccurrence().getId());

      String zone = start.getZone().getId();
      assertNotNull(zone, row);
      assertEquals(zone, secondDate.getStart().toInstant(), row.getStart().toInstant());
      assertEquals(zone, secondDate.getEnd().toInstant(), row.getEnd().toInstant());
      assertFalse(zone, row.getOccurrence().isDatesModified());
      assertEquals(zone,
                   row.getId(),
                   agendaEventService.saveEventExceptionalOccurrence(series.getId(), secondDate.getOccurrence().getId()).getId());

      // A change of its series anchors its unmarked dates on the series again
      agendaEventService.updateEventFields(series.getId(), getFields("summary", "Renamed"), true, false, user1IdentityId);

      Event renamed = agendaEventService.getEventById(row.getId());
      assertEquals(zone, "Renamed", renamed.getSummary());
      assertEquals(zone, secondDate.getStart().toInstant(), renamed.getStart().toInstant());
      assertFalse(zone, renamed.getOccurrence().isDatesModified());
    }
  }

  @Test
  public void testSaveAllDayExceptionalOccurrenceKeepsItsDateWestOfUtc() throws Exception { // NOSONAR
    checkAllDayExceptionalOccurrencesKeepTheirDates(ZoneId.of("America/New_York"));
  }

  @Test
  public void testSaveAllDayExceptionalOccurrenceKeepsItsDateEastOfUtc() throws Exception { // NOSONAR
    checkAllDayExceptionalOccurrencesKeepTheirDates(ZoneId.of("Europe/Paris"));
  }

  private void checkAllDayExceptionalOccurrencesKeepTheirDates(ZoneId seriesZone) throws Exception { // NOSONAR
    LocalDate firstDate = LocalDate.now().plusDays(3);
    LocalDate earlierDate = firstDate;
    LocalDate laterDate = firstDate.plusDays(1);
    ZonedDateTime start = firstDate.atStartOfDay(seriesZone);
    ZonedDateTime end = start.plusDays(1).minusSeconds(1);
    long userIdentityId = Long.parseLong(testuser1Identity.getId());

    Event series = newEventInstance(start, end, true);
    series.setTimeZoneId(seriesZone);
    series.setRecurrence(new EventRecurrence(0,
                                             firstDate.plusDays(6),
                                             0,
                                             EventRecurrenceType.DAILY,
                                             EventRecurrenceFrequency.DAILY,
                                             1,
                                             null,
                                             null,
                                             null,
                                             null,
                                             null,
                                             null,
                                             null,
                                             null,
                                             null,
                                             null,
                                             null));
    series = createEvent(series, userIdentityId, testuser1Identity);
    long seriesId = series.getId();

    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series,
                                                                             start.minusDays(1),
                                                                             start.plusDays(7),
                                                                             seriesZone,
                                                                             0);
    ZonedDateTime earlierId = findOccurrenceId(occurrences, earlierDate);
    ZonedDateTime laterId = findOccurrenceId(occurrences, laterDate);

    Event firstCall = agendaEventService.saveEventExceptionalOccurrence(seriesId, laterId);
    Event secondCall = agendaEventService.saveEventExceptionalOccurrence(seriesId, earlierId);
    Event thirdCall = agendaEventService.saveEventExceptionalOccurrence(seriesId, laterId);

    assertEquals(laterDate, firstCall.getStart().withZoneSameInstant(ZoneOffset.UTC).toLocalDate());
    assertEquals(laterDate, firstCall.getOccurrence().getId().toLocalDate());
    assertEquals(earlierDate, secondCall.getStart().withZoneSameInstant(ZoneOffset.UTC).toLocalDate());
    assertEquals(earlierDate, secondCall.getOccurrence().getId().toLocalDate());
    assertNotEquals(firstCall.getId(), secondCall.getId());
    assertEquals(firstCall.getId(), thirdCall.getId());
    Event seriesZoneMidnightCall = agendaEventService.saveEventExceptionalOccurrence(seriesId,
                                                                                      laterDate.atStartOfDay(seriesZone));
    assertEquals(firstCall.getId(), seriesZoneMidnightCall.getId());

    List<Event> exceptionalOccurrences = agendaEventService.getExceptionalOccurrenceEvents(seriesId, seriesZone, userIdentityId);
    assertEquals(2, exceptionalOccurrences.size());
    Set<LocalDate> dates = new HashSet<>();
    for (Event exceptionalOccurrence : exceptionalOccurrences) {
      dates.add(exceptionalOccurrence.getStart().withZoneSameInstant(seriesZone).toLocalDate());
    }
    assertEquals(new HashSet<>(Arrays.asList(earlierDate, laterDate)), dates);
  }

  @Test
  public void testSaveAllDayExceptionalOccurrenceFromParisOffsetIdReusesRow() throws Exception { // NOSONAR
    ZoneId seriesZone = ZoneId.of("Europe/Paris");
    LocalDate date = LocalDate.now().plusDays(4);
    ZonedDateTime utcMidnight = date.atStartOfDay(ZoneOffset.UTC);
    ZoneOffset offset = seriesZone.getRules().getOffset(date.atStartOfDay(seriesZone).toInstant());
    ZonedDateTime mcpId = AgendaDateUtils.parseRFC3339ToZonedDateTime(date + "T00:00:00" + offset.getId(), ZoneOffset.UTC);
    checkAllDayExceptionalOccurrenceSavedTwice(seriesZone, date, utcMidnight, mcpId);
  }

  @Test
  public void testSaveAllDayExceptionalOccurrenceFromNewYorkUserIdReusesRow() throws Exception { // NOSONAR
    ZoneId seriesZone = ZoneId.of("America/New_York");
    LocalDate date = LocalDate.now().plusDays(4);
    ZonedDateTime utcMidnight = date.atStartOfDay(ZoneOffset.UTC);
    String formatted = AgendaDateUtils.toRFC3339Date(utcMidnight.withZoneSameInstant(seriesZone));
    ZonedDateTime mcpId = AgendaDateUtils.parseRFC3339ToZonedDateTime(formatted, ZoneOffset.UTC);
    checkAllDayExceptionalOccurrenceSavedTwice(seriesZone, date, utcMidnight, mcpId);
  }

  private void checkAllDayExceptionalOccurrenceSavedTwice(ZoneId seriesZone,
                                                          LocalDate date,
                                                          ZonedDateTime utcMidnight,
                                                          ZonedDateTime otherId) throws Exception { // NOSONAR
    ZonedDateTime start = date.atStartOfDay(seriesZone);
    ZonedDateTime end = start.plusDays(1).minusSeconds(1);
    long userIdentityId = Long.parseLong(testuser1Identity.getId());

    Event series = newEventInstance(start, end, true);
    series.setTimeZoneId(seriesZone);
    series.setRecurrence(new EventRecurrence(0,
                                             date.plusDays(6),
                                             0,
                                             EventRecurrenceType.DAILY,
                                             EventRecurrenceFrequency.DAILY,
                                             1,
                                             null,
                                             null,
                                             null,
                                             null,
                                             null,
                                             null,
                                             null,
                                             null,
                                             null,
                                             null,
                                             null));
    series = createEvent(series, userIdentityId, testuser1Identity);
    long seriesId = series.getId();

    Event first = agendaEventService.saveEventExceptionalOccurrence(seriesId, utcMidnight);
    Event second = agendaEventService.saveEventExceptionalOccurrence(seriesId, otherId);

    assertEquals(first.getId(), second.getId());
    assertEquals(date, first.getOccurrence().getId().toLocalDate());
    assertEquals(date, second.getOccurrence().getId().toLocalDate());
    assertEquals(date, second.getStart().withZoneSameInstant(ZoneOffset.UTC).toLocalDate());
    assertEquals(1, agendaEventService.getExceptionalOccurrenceEvents(seriesId, seriesZone, userIdentityId).size());
  }

  private ZonedDateTime findOccurrenceId(List<Event> occurrences, LocalDate date) {
    for (Event occurrence : occurrences) {
      ZonedDateTime id = occurrence.getOccurrence().getId();
      if (id.toLocalDate().equals(date)) {
        return id;
      }
    }
    fail("No occurrence for " + date);
    return null;
  }

  /**
   * Pre-existing gap closed with eXIP 7.3.0.20 (EXO-89479, closing review):
   * getEventOccurrence checked canAccessEvent only when a stored exceptional
   * occurrence existed, so a computed occurrence of any recurring event was
   * served to any authenticated caller through
   * GET /v1/agenda/events/occurrence/{parentEventId}/{occurrenceId}. The check
   * now runs on the parent, for both branches.
   */
  @Test
  public void testGetEventOccurrenceRefusesWhoeverCannotAccessTheParent() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    long memberId = Long.parseLong(testuser2Identity.getId()); // member of the space, not invited
    long outsiderId = Long.parseLong(testuser4Identity.getId()); // neither member nor invited

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(event.clone(), creatorId, testuser1Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 2);
    ZonedDateTime occurrenceId = occurrences.get(1).getOccurrence().getId();

    // A computed occurrence: served to whoever can access the series
    assertNotNull(agendaEventService.getEventOccurrence(series.getId(), occurrenceId, ZoneOffset.UTC, memberId));
    try {
      agendaEventService.getEventOccurrence(series.getId(), occurrenceId, ZoneOffset.UTC, outsiderId);
      fail("a user who can't access the series can't read one of its computed occurrences");
    } catch (IllegalAccessException e) {
      // Expected
    }

    // Once stored as an exceptional occurrence, the same rule applies
    Event exceptionalOccurrence = agendaEventService.saveEventExceptionalOccurrence(series.getId(), occurrenceId);
    assertNotNull(exceptionalOccurrence);
    assertNotNull(agendaEventService.getEventOccurrence(series.getId(), occurrenceId, ZoneOffset.UTC, memberId));
    try {
      agendaEventService.getEventOccurrence(series.getId(), occurrenceId, ZoneOffset.UTC, outsiderId);
      fail("a user who can't access the series can't read one of its exceptional occurrences");
    } catch (IllegalAccessException e) {
      // Expected
    }
  }

  /**
   * The check is on the event served, not on the parent for every branch:
   * someone invited on one stored occurrence only, neither a member of the
   * space nor an attendee of the series, reads that occurrence through the
   * occurrence address exactly as by id (the event dialog refreshes a stored
   * occurrence through that address), and still nothing else of the series.
   */
  @Test
  public void testGetEventOccurrenceServesAnInviteeOfTheStoredOccurrenceOnly() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    long rowInviteeId = Long.parseLong(testuser5Identity.getId()); // not a member, not on the series

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(event.clone(), creatorId, testuser1Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 3);

    // The organiser invites testuser5 on one occurrence only (the form's
    // "this occurrence" save, or the attendee drawer of that occurrence)
    Event storedOccurrence = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                              occurrences.get(0).getOccurrence().getId());
    // The address the client uses is the one the row carries on the wire
    ZonedDateTime storedOccurrenceId = storedOccurrence.getOccurrence().getId();
    ZonedDateTime computedOccurrenceId = occurrences.get(2).getOccurrence().getId();
    // Both branches are genuinely exercised below
    assertNotNull("the stored row must be reachable by its own occurrence id",
                  agendaEventService.getExceptionalOccurrenceEvent(series.getId(), storedOccurrenceId));
    assertNull("the other date must have no stored row, else the computed branch is not exercised",
               agendaEventService.getExceptionalOccurrenceEvent(series.getId(), computedOccurrenceId));
    List<EventAttendee> rowAttendees = new ArrayList<>(agendaEventAttendeeService.getEventAttendees(storedOccurrence.getId())
                                                                                  .getEventAttendees());
    rowAttendees.add(new EventAttendee(0, storedOccurrence.getId(), rowInviteeId, null));
    agendaEventAttendeeService.saveEventAttendees(agendaEventService.getEventById(storedOccurrence.getId()),
                                                  rowAttendees,
                                                  creatorId,
                                                  false,
                                                  false,
                                                  new AgendaEventModification(storedOccurrence.getId(),
                                                                              storedOccurrence.getCalendarId(),
                                                                              creatorId));
    assertTrue(agendaEventAttendeeService.isEventAttendee(storedOccurrence.getId(), rowInviteeId));
    assertFalse(agendaEventAttendeeService.isEventAttendee(series.getId(), rowInviteeId));

    // Served through the occurrence address, as by id
    assertNotNull(agendaEventService.getEventOccurrence(series.getId(), storedOccurrenceId, ZoneOffset.UTC, rowInviteeId));
    assertNotNull(agendaEventService.getEventById(storedOccurrence.getId(), ZoneOffset.UTC, rowInviteeId));
    // and refused on a computed occurrence of the same series, whose parent they can't access
    try {
      agendaEventService.getEventOccurrence(series.getId(), computedOccurrenceId, ZoneOffset.UTC, rowInviteeId);
      fail("an invitee of one stored occurrence can't read the other occurrences of the series");
    } catch (IllegalAccessException e) {
      // Expected
    }
  }

  /*
   * eXIP 7.3.0.20, US06 prerequisite: a change on a series reaches the dates
   * that were individually modified instead of deleting them. Until this
   * change, any save of a recurrent event dropped every exceptional occurrence
   * it had, so correcting a summary discarded a room changed on one date, a
   * cancelled date, and the attendees and answers attached to both.
   */

  @Test
  public void testSeriesChangeKeepsTheDatesThatWereIndividuallyModified() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(event.clone(), creatorId, testuser1Identity, testuser2Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 2);

    // The organiser changes the room of one date only
    Event occurrence = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                        occurrences.get(1).getOccurrence().getId());
    List<EventAttendee> occurrenceAttendees = agendaEventAttendeeService.getEventAttendees(occurrence.getId())
                                                                       .getEventAttendees();
    Event occurrenceToUpdate = agendaEventService.getEventById(occurrence.getId(), ZoneOffset.UTC, creatorId).clone();
    occurrenceToUpdate.setLocation("room B");
    agendaEventService.updateEvent(occurrenceToUpdate,
                                   occurrenceAttendees,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    assertEquals("room B", agendaEventService.getEventById(occurrence.getId()).getLocation());

    // The organiser's next gesture is another request
    restartTransaction();

    // then corrects the summary of the whole series
    Event seriesToUpdate = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
    seriesToUpdate.setSummary("weekly sync");
    agendaEventService.updateEvent(seriesToUpdate,
                                   agendaEventAttendeeService.getEventAttendees(series.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);

    Event keptOccurrence = agendaEventService.getEventById(occurrence.getId());
    assertNotNull("a change on the series must not delete the dates that were individually modified", keptOccurrence);
    assertEquals("the property customised on that date is kept", "room B", keptOccurrence.getLocation());
    assertEquals("the property changed on the series reaches that date", "weekly sync", keptOccurrence.getSummary());
    assertFalse("the attendee list of that date survives with it",
                agendaEventAttendeeService.getEventAttendees(keptOccurrence.getId()).getEventAttendees().isEmpty());
  }

  @Test
  public void testSeriesChangeDropsADateItsRecurrenceNoLongerProduces() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(event.clone(), creatorId, testuser1Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 3);
    Event lastOccurrence = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                            occurrences.get(2).getOccurrence().getId());
    assertNotNull(agendaEventService.getEventById(lastOccurrence.getId()));

    // The organiser's next gesture is another request
    restartTransaction();

    // The organiser makes the meeting weekly instead of daily, so the days in
    // between are no longer produced
    ZonedDateTime lastOccurrenceId = lastOccurrence.getOccurrence().getId();
    Event seriesToUpdate = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
    seriesToUpdate.getRecurrence().setType(EventRecurrenceType.WEEKLY);
    seriesToUpdate.getRecurrence().setFrequency(EventRecurrenceFrequency.WEEKLY);
    agendaEventService.updateEvent(seriesToUpdate,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);

    Event reloadedSeries = agendaEventService.getEventById(series.getId());
    assertNotNull(reloadedSeries.getRecurrence());
    LocalDate droppedDay = lastOccurrenceId.withZoneSameInstant(ZoneOffset.UTC).toLocalDate();
    assertTrue("precondition: the shortened recurrence must no longer produce that date",
               Utils.getOccurrences(reloadedSeries, droppedDay.minusDays(1), droppedDay.plusDays(1), 3)
                    .stream()
                    .noneMatch(occ -> occ.getOccurrence() != null
                        && occ.getOccurrence().getId().withZoneSameInstant(ZoneOffset.UTC).toLocalDate().isEqual(droppedDay)));

    assertNull("a date the recurrence no longer produces is the one case where its row is dropped",
               agendaEventService.getEventById(lastOccurrence.getId()));
  }

  /**
   * The people a series gains and loses reach the dates individually modified,
   * while the people invited on one of those dates alone stay there: the
   * per-property rule applied to a set.
   */
  @Test
  public void testSeriesMembershipChangeReachesTheDatesIndividuallyModified() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    long removedId = Long.parseLong(testuser2Identity.getId());
    long addedId = Long.parseLong(testuser3Identity.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(event.clone(), creatorId, testuser1Identity, testuser2Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 2);
    Event occurrence = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                        occurrences.get(1).getOccurrence().getId());
    assertTrue(agendaEventAttendeeService.isEventAttendee(occurrence.getId(), removedId));
    assertFalse(agendaEventAttendeeService.isEventAttendee(occurrence.getId(), addedId));

    restartTransaction();

    // The participant about to be removed has set a reminder on that date
    List<EventReminder> removedAttendeeReminders = new ArrayList<>();
    removedAttendeeReminders.add(new EventReminder(removedId, 30, ReminderPeriodType.MINUTE));
    agendaEventReminderService.saveEventReminders(agendaEventService.getEventById(occurrence.getId()),
                                                  removedAttendeeReminders,
                                                  removedId);
    restartTransaction();
    assertFalse("precondition: the reminder is stored on that date",
                agendaEventReminderService.getEventReminders(occurrence.getId(), removedId).isEmpty());

    // The organiser swaps one participant for another on the whole series
    Event seriesToUpdate = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
    List<EventAttendee> newSeriesAttendees = new ArrayList<>();
    newSeriesAttendees.add(new EventAttendee(0, series.getId(), creatorId, null));
    newSeriesAttendees.add(new EventAttendee(0, series.getId(), addedId, null));
    agendaEventService.updateEvent(seriesToUpdate,
                                   newSeriesAttendees,
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);

    assertFalse("someone removed from the series loses the dates individually modified too",
                agendaEventAttendeeService.isEventAttendee(occurrence.getId(), removedId));
    assertTrue("and someone added to the series gains them",
               agendaEventAttendeeService.isEventAttendee(occurrence.getId(), addedId));
    // A reminder is sent from its own stored trigger date with no attendance
    // check, so leaving it behind would keep reminding someone of a date they
    // are no longer invited to. The row used to be deleted and the database
    // cascaded them; now it is the merge's job
    assertTrue("and their reminders on that date go with them",
               agendaEventReminderService.getEventReminders(occurrence.getId(), removedId).isEmpty());
  }

  /**
   * The date half of the rule: a date whose times were moved on purpose keeps
   * them when the series moves, a date that never was follows the series.
   */
  @Test
  public void testOccurrenceTimesFollowTheSeriesUnlessTheyWereMoved() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0).withHour(9).withMinute(0).withSecond(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());

    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(event.clone(), creatorId, testuser1Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 2);
    Event followingDate = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                           occurrences.get(0).getOccurrence().getId());
    Event movedDate = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                       occurrences.get(1).getOccurrence().getId());
    // A room of its own keeps that date as a row; everything else stays the series'
    Event followingDateUpdate = agendaEventService.getEventById(followingDate.getId(), ZoneOffset.UTC, creatorId).clone();
    followingDateUpdate.setLocation("room B");
    agendaEventService.updateEvent(followingDateUpdate,
                                   agendaEventAttendeeService.getEventAttendees(followingDate.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    restartTransaction();

    // One date is moved two hours later on its own
    Event movedUpdate = agendaEventService.getEventById(movedDate.getId(), ZoneOffset.UTC, creatorId).clone();
    ZonedDateTime movedStart = movedUpdate.getStart().plusHours(2);
    movedUpdate.setStart(movedStart);
    movedUpdate.setEnd(movedUpdate.getEnd().plusHours(2));
    agendaEventService.updateEvent(movedUpdate,
                                   agendaEventAttendeeService.getEventAttendees(movedDate.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    assertTrue("precondition: saving an occurrence with other times marks it as moved",
               agendaEventService.getEventById(movedDate.getId()).getOccurrence().isDatesModified());
    ZonedDateTime keptStart = agendaEventService.getEventById(movedDate.getId()).getStart();
    ZonedDateTime followingStartBefore = agendaEventService.getEventById(followingDate.getId()).getStart();

    restartTransaction();

    // The organiser then moves the whole series one hour later
    Event seriesToUpdate = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
    seriesToUpdate.setStart(seriesToUpdate.getStart().plusHours(1));
    seriesToUpdate.setEnd(seriesToUpdate.getEnd().plusHours(1));
    agendaEventService.updateEvent(seriesToUpdate,
                                   agendaEventAttendeeService.getEventAttendees(series.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);

    assertEquals("a date that was never moved follows the series",
                 followingStartBefore.plusHours(1).toInstant(),
                 agendaEventService.getEventById(followingDate.getId()).getStart().toInstant());
    assertEquals("a date moved on purpose keeps its own times",
                 keptStart.toInstant(),
                 agendaEventService.getEventById(movedDate.getId()).getStart().toInstant());
  }

  /**
   * The merge is reachable from two entry points: the full save above, and a
   * patch that says it applies to every occurrence — the one the padlock of the
   * event page and a drag on the calendar both use.
   */
  @Test
  public void testWholeSeriesPatchKeepsTheDatesIndividuallyModified() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(event.clone(), creatorId, testuser1Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 2);
    Event occurrence = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                        occurrences.get(1).getOccurrence().getId());
    restartTransaction();

    Event occurrenceToUpdate = agendaEventService.getEventById(occurrence.getId(), ZoneOffset.UTC, creatorId).clone();
    occurrenceToUpdate.setLocation("room B");
    agendaEventService.updateEvent(occurrenceToUpdate,
                                   agendaEventAttendeeService.getEventAttendees(occurrence.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    restartTransaction();

    // The organiser patches the summary of every occurrence
    agendaEventService.updateEventFields(series.getId(), getFields("summary", "weekly sync"), true, false, creatorId);

    Event keptOccurrence = agendaEventService.getEventById(occurrence.getId());
    assertNotNull("a patch applied to every occurrence must not delete the dates individually modified", keptOccurrence);
    assertEquals("the property customised on that date is kept", "room B", keptOccurrence.getLocation());
    assertEquals("the patched property reaches that date", "weekly sync", keptOccurrence.getSummary());
  }

  /**
   * When a date follows a move of its series, the reminders of every attendee
   * follow it too. A trigger date is stored, never recomputed when it falls
   * due, and the recomputation that reaches occurrences elsewhere works on the
   * acting user alone — so the attendee who is not the one saving is the case
   * to pin.
   */
  @Test
  public void testRemindersOfEveryAttendeeFollowAMovedOccurrence() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0).withHour(9).withMinute(0).withSecond(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    long otherAttendeeId = Long.parseLong(testuser2Identity.getId());

    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(event.clone(), creatorId, testuser1Identity, testuser2Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 1);
    Event occurrence = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                        occurrences.get(0).getOccurrence().getId());
    restartTransaction();

    // The other attendee sets a reminder of their own on that date
    List<EventReminder> otherAttendeeReminders = new ArrayList<>();
    otherAttendeeReminders.add(new EventReminder(otherAttendeeId, 30, ReminderPeriodType.MINUTE));
    agendaEventReminderService.saveEventReminders(agendaEventService.getEventById(occurrence.getId()),
                                                  otherAttendeeReminders,
                                                  otherAttendeeId);
    restartTransaction();

    List<EventReminder> before = agendaEventReminderService.getEventReminders(occurrence.getId(), otherAttendeeId);
    assertFalse("precondition: the other attendee has a reminder on that date", before.isEmpty());
    ZonedDateTime triggerBefore = before.get(0).getDatetime();
    assertNotNull(triggerBefore);

    // The organiser moves the whole series one hour later
    Event seriesToUpdate = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
    seriesToUpdate.setStart(seriesToUpdate.getStart().plusHours(1));
    seriesToUpdate.setEnd(seriesToUpdate.getEnd().plusHours(1));
    agendaEventService.updateEvent(seriesToUpdate,
                                   agendaEventAttendeeService.getEventAttendees(series.getId()).getEventAttendees(),
                                   Collections.emptyList(),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);

    List<EventReminder> after = agendaEventReminderService.getEventReminders(occurrence.getId(), otherAttendeeId);
    assertFalse("the reminder of an attendee who is not saving must survive the move", after.isEmpty());
    assertEquals("and must point at the new time, not the old one",
                 triggerBefore.plusHours(1).toInstant(),
                 after.get(0).getDatetime().toInstant());
  }

  /**
   * A row the reminder job materialises carries nothing of its own: a change
   * on the series drops it rather than merging into it, and the job rebuilds it
   * from the new series when the date comes near. A row somebody customised is
   * kept and merged. This is what bounds a series save to the dates a user
   * touched.
   */
  @Test
  public void testSeriesChangeDropsTheDatesThatCarryNoUserIntent() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(event.clone(), creatorId, testuser1Identity, testuser2Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(3), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 3);

    // Materialised the way the reminder job does it, nothing changed on it
    Event inheritedRow = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                          occurrences.get(1).getOccurrence().getId());
    // Customised by the organiser: another room on that date
    Event customisedRow = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                           occurrences.get(2).getOccurrence().getId());
    Event customisedToUpdate = agendaEventService.getEventById(customisedRow.getId(), ZoneOffset.UTC, creatorId).clone();
    customisedToUpdate.setLocation("room B");
    agendaEventService.updateEvent(customisedToUpdate,
                                   agendaEventAttendeeService.getEventAttendees(customisedRow.getId()).getEventAttendees(),
                                   agendaEventConferenceService.getEventConferences(customisedRow.getId()),
                                   agendaEventReminderService.getEventReminders(customisedRow.getId(), creatorId),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    restartTransaction();

    // The organiser corrects the summary of the whole series
    saveSeriesSummary(series, "weekly sync", creatorId);

    assertNull("a row that carries nothing of its own is dropped by a change on the series",
               agendaEventService.getEventById(inheritedRow.getId()));
    Event kept = agendaEventService.getEventById(customisedRow.getId());
    assertNotNull("a row somebody customised is kept", kept);
    assertEquals("the property customised on that date is kept", "room B", kept.getLocation());
    assertEquals("the property changed on the series reaches that date", "weekly sync", kept.getSummary());
  }

  /**
   * A new meeting link on the series reaches the dates individually modified
   * whose links were the series' own, and leaves alone a date with a link of
   * its own: the three-way rule of the properties, applied to the conference
   * list. Without it the dates kept for a customisation of their own would
   * keep the old link.
   */
  @Test
  public void testSeriesConferenceChangeReachesTheDatesIndividuallyModified() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(event.clone(), creatorId, testuser1Identity, testuser2Identity);
    assertFalse("precondition: the series carries a conference",
                agendaEventConferenceService.getEventConferences(series.getId()).isEmpty());
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(3), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 3);

    // A date with another room and the series' own link
    Event inheritedLinkRow = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                              occurrences.get(1).getOccurrence().getId());
    Event inheritedLinkToUpdate = agendaEventService.getEventById(inheritedLinkRow.getId(), ZoneOffset.UTC, creatorId).clone();
    inheritedLinkToUpdate.setLocation("room B");
    agendaEventService.updateEvent(inheritedLinkToUpdate,
                                   agendaEventAttendeeService.getEventAttendees(inheritedLinkRow.getId()).getEventAttendees(),
                                   agendaEventConferenceService.getEventConferences(inheritedLinkRow.getId()),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    // A date with a link of its own
    Event ownLinkRow = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                        occurrences.get(2).getOccurrence().getId());
    Event ownLinkToUpdate = agendaEventService.getEventById(ownLinkRow.getId(), ZoneOffset.UTC, creatorId).clone();
    agendaEventService.updateEvent(ownLinkToUpdate,
                                   agendaEventAttendeeService.getEventAttendees(ownLinkRow.getId()).getEventAttendees(),
                                   Collections.singletonList(new EventConference(0, ownLinkRow.getId(), "webrtc", "own_uri", null, null, null)),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);
    restartTransaction();

    // The organiser changes the meeting link of the whole series
    Event seriesToUpdate = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
    agendaEventService.updateEvent(seriesToUpdate,
                                   agendaEventAttendeeService.getEventAttendees(series.getId()).getEventAttendees(),
                                   Collections.singletonList(new EventConference(0, series.getId(), "webrtc", "conf_uri_v2", null, null, null)),
                                   Collections.emptyList(),
                                   null,
                                   null,
                                   false,
                                   creatorId);

    assertEquals("the series' new link reaches the date that carried the series' link",
                 Collections.singletonList("conf_uri_v2"),
                 agendaEventConferenceService.getEventConferences(inheritedLinkRow.getId())
                                             .stream()
                                             .map(EventConference::getUrl)
                                             .toList());
    assertEquals("the date with a link of its own keeps it",
                 Collections.singletonList("own_uri"),
                 agendaEventConferenceService.getEventConferences(ownLinkRow.getId())
                                             .stream()
                                             .map(EventConference::getUrl)
                                             .toList());
  }


  /**
   * The organiser's gesture the intent tests share: the summary of the series
   * changes, its attendees, conferences and the organiser's own reminders are
   * saved as they are.
   */
  private void saveSeriesSummary(Event series, String summary, long creatorId) throws Exception {
    Event seriesToUpdate = agendaEventService.getEventById(series.getId(), ZoneOffset.UTC, creatorId).clone();
    seriesToUpdate.setSummary(summary);
    agendaEventService.updateEvent(seriesToUpdate,
                                   agendaEventAttendeeService.getEventAttendees(series.getId()).getEventAttendees(),
                                   agendaEventConferenceService.getEventConferences(series.getId()),
                                   agendaEventReminderService.getEventReminders(series.getId(), creatorId),
                                   null,
                                   null,
                                   false,
                                   creatorId);
  }

  /**
   * Finding 14 of the integration review, settled by the PO on 2026-10-05: a
   * "this and upcoming" split keeps the dates the organiser had customised
   * from the split point on, answers included. The client creates the
   * continuing series first, moves those dates under it, then shortens the
   * first series — the order this pins, with what each date keeps and takes:
   * its own customisation, and the change the split made to the series, as a
   * save of the whole series would give it (the PO's rule of 2026-09-23).
   */
  @Test
  public void testThisAndUpcomingSplitKeepsTheDatesCustomisedAfterTheSplit() throws Exception { // NOSONAR
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withNano(0).withHour(9).withMinute(0).withSecond(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    long inviteeId = Long.parseLong(testuser2Identity.getId());

    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setCalendarId(spaceCalendar.getId());
    event.getRecurrence().setUntil(start.plusDays(6).toLocalDate());
    Event first = createEvent(event.clone(), creatorId, testuser1Identity, testuser2Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(first, start, start.plusDays(7), ZoneOffset.UTC, 0);
    assertTrue("precondition: a week of dates", occurrences.size() >= 6);

    // One date customised before the split point, two after it — a room of
    // its own on day 4, an answer on day 5. The organiser splits on day 3.
    Event before = customiseLocation(first, occurrences.get(1), "room before the split", creatorId);
    Event after = customiseLocation(first, occurrences.get(4), "room after the split", creatorId);
    Event answered = agendaEventService.saveEventExceptionalOccurrence(first.getId(), occurrences.get(5).getOccurrence().getId());
    agendaEventAttendeeService.sendEventResponse(answered.getId(), inviteeId, EventAttendeeResponse.ACCEPTED);
    restartTransaction();
    ZonedDateTime splitDate = occurrences.get(3).getOccurrence().getId();

    // The continuing series as the client creates it: the first series' rule
    // and fields from the split date on, renamed by the split
    Event continuation = agendaEventService.getEventById(first.getId(), ZoneOffset.UTC, creatorId).clone();
    continuation.setId(0);
    continuation.setStart(occurrences.get(3).getStart());
    continuation.setEnd(occurrences.get(3).getEnd());
    continuation.setSummary("renamed by the split");
    Event second = createEvent(continuation, creatorId, testuser1Identity, testuser2Identity);
    restartTransaction();

    List<Long> kept = agendaEventService.moveExceptionalOccurrences(first.getId(), second.getId(), splitDate, creatorId);
    restartTransaction();
    assertEquals("the two dates customised from the split point on move, the one before stays", 2, kept.size());
    assertTrue(kept.contains(after.getId()));
    assertTrue(kept.contains(answered.getId()));

    // The first series is shortened to the day before the split, as the client
    // does last — the day read in the event zone, where the client reads it in
    // the browser zone
    Event shortened = agendaEventService.getEventById(first.getId(), ZoneOffset.UTC, creatorId).clone();
    shortened.getRecurrence().setUntil(splitDate.withZoneSameInstant(first.getTimeZoneId()).toLocalDate().minusDays(1));
    updateSeries(shortened, creatorId);
    restartTransaction();
    // The stored rule is checked as written: the until a read gives back is a
    // day in the JVM zone (EntityMapper.fromEntity, TASK-39591), which the
    // test base sets to another zone than the event one on purpose
    ZonedDateTime expectedUntil = splitDate.withZoneSameInstant(first.getTimeZoneId())
                                           .toLocalDate()
                                           .minusDays(1)
                                           .atStartOfDay(first.getTimeZoneId())
                                           .plusDays(1)
                                           .minusSeconds(1)
                                           .withZoneSameInstant(ZoneOffset.UTC);
    String storedRule = agendaEventService.getEventById(first.getId()).getRecurrence().getRrule();
    assertTrue("precondition: the first series now ends the day before the split (" + storedRule + ")",
               storedRule.contains("UNTIL=" + expectedUntil.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'"))));

    Event keptAfter = agendaEventService.getEventById(after.getId());
    assertNotNull("a date customised after the split point survives the split", keptAfter);
    assertEquals("under the continuing series", second.getId(), keptAfter.getParentId());
    assertEquals("with its own room", "room after the split", keptAfter.getLocation());
    assertEquals("and the name the split gave the series, as a save of the whole series would",
                 "renamed by the split",
                 keptAfter.getSummary());
    Event keptAnswered = agendaEventService.getEventById(answered.getId());
    assertNotNull("so does a date answered after the split point", keptAnswered);
    assertEquals(second.getId(), keptAnswered.getParentId());
    assertEquals("with the answer given on it",
                 EventAttendeeResponse.ACCEPTED,
                 agendaEventAttendeeService.getEventResponse(answered.getId(), null, inviteeId));
    Event keptBefore = agendaEventService.getEventById(before.getId());
    assertNotNull("a date customised before the split point stays where it was", keptBefore);
    assertEquals(first.getId(), keptBefore.getParentId());
    assertEquals("room before the split", keptBefore.getLocation());
    assertTrue("the first series keeps no date from the split point on",
               agendaEventService.getExceptionalOccurrenceEvents(first.getId(), ZoneOffset.UTC, creatorId)
                                 .stream()
                                 .allMatch(row -> row.getOccurrence().getId().isBefore(splitDate)));
    // The page resolves the moved date under the continuing series
    Event resolved = agendaEventService.getEventOccurrence(second.getId(),
                                                           occurrences.get(4).getOccurrence().getId(),
                                                           ZoneOffset.UTC,
                                                           creatorId);
    assertNotNull(resolved);
    assertEquals(after.getId(), resolved.getId());
  }

  /**
   * A split from today or tomorrow meets dates the continuing series already
   * holds a row for: its creation broadcasts exo.agenda.event.created, and the
   * reminder computing listener, inline, materialises its next days — done
   * here by hand, the listener being out of the services test configuration.
   * Each date keeps one row: the moved one when it carries an answer, the
   * continuation's own when the moved one carried nothing and was dropped.
   */
  @Test
  public void testThisAndUpcomingSplitLeavesOneRowPerDate() throws Exception { // NOSONAR
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withNano(0).withHour(9).withMinute(0).withSecond(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    long inviteeId = Long.parseLong(testuser2Identity.getId());

    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setCalendarId(spaceCalendar.getId());
    event.getRecurrence().setUntil(start.plusDays(6).toLocalDate());
    Event first = createEvent(event.clone(), creatorId, testuser1Identity, testuser2Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(first, start, start.plusDays(7), ZoneOffset.UTC, 0);
    assertTrue("precondition: a week of dates", occurrences.size() >= 6);
    ZonedDateTime answeredDate = occurrences.get(4).getOccurrence().getId();
    ZonedDateTime plainDate = occurrences.get(5).getOccurrence().getId();
    Event answered = agendaEventService.saveEventExceptionalOccurrence(first.getId(), answeredDate);
    agendaEventAttendeeService.sendEventResponse(answered.getId(), inviteeId, EventAttendeeResponse.ACCEPTED);
    Event plain = agendaEventService.saveEventExceptionalOccurrence(first.getId(), plainDate);
    restartTransaction();

    Event continuation = agendaEventService.getEventById(first.getId(), ZoneOffset.UTC, creatorId).clone();
    continuation.setId(0);
    continuation.setStart(occurrences.get(3).getStart());
    continuation.setEnd(occurrences.get(3).getEnd());
    continuation.setSummary("renamed by the split");
    Event second = createEvent(continuation, creatorId, testuser1Identity, testuser2Identity);
    // What the listener does on the continuation's creation
    Event secondOwnAnswered = agendaEventService.saveEventExceptionalOccurrence(second.getId(), answeredDate);
    Event secondOwnPlain = agendaEventService.saveEventExceptionalOccurrence(second.getId(), plainDate);
    restartTransaction();
    assertNotEquals("precondition: the continuation holds its own row for the answered date",
                    answered.getId(),
                    secondOwnAnswered.getId());

    List<Long> kept = agendaEventService.moveExceptionalOccurrences(first.getId(),
                                                                    second.getId(),
                                                                    occurrences.get(3).getOccurrence().getId(),
                                                                    creatorId);
    restartTransaction();
    assertEquals("the answered date is kept, the date with nothing of its own is dropped by the merge",
                 Collections.singletonList(answered.getId()),
                 kept);

    List<Event> secondRows = agendaEventService.getExceptionalOccurrenceEvents(second.getId(), ZoneOffset.UTC, creatorId);
    List<Long> answeredDateRows = secondRows.stream()
                                            .filter(row -> row.getOccurrence().getId().isEqual(answeredDate))
                                            .map(Event::getId)
                                            .toList();
    assertEquals("one row for the answered date, the moved one", Collections.singletonList(answered.getId()), answeredDateRows);
    assertNull("the continuation's own row for that date is gone", agendaEventService.getEventById(secondOwnAnswered.getId()));
    assertEquals("with the answer given on it",
                 EventAttendeeResponse.ACCEPTED,
                 agendaEventAttendeeService.getEventResponse(answered.getId(), null, inviteeId));
    List<Long> plainDateRows = secondRows.stream()
                                         .filter(row -> row.getOccurrence().getId().isEqual(plainDate))
                                         .map(Event::getId)
                                         .toList();
    assertEquals("one row for the date that carried nothing: the continuation's own, which its reminders are sent from",
                 Collections.singletonList(secondOwnPlain.getId()),
                 plainDateRows);
    assertNull(agendaEventService.getEventById(plain.getId()));
  }

  /**
   * The other half of the one-row rule: a row the continuing series holds for
   * a moved date is kept when it carries something of its own against the
   * continuing series — the case of a move called again after someone answered
   * on the continuation's row. Both rows stay, and the one-row rule logs it.
   */
  @Test
  public void testThisAndUpcomingSplitKeepsAContinuationRowThatCarriesAnAnswer() throws Exception { // NOSONAR
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withNano(0).withHour(9).withMinute(0).withSecond(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    long inviteeId = Long.parseLong(testuser2Identity.getId());

    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setCalendarId(spaceCalendar.getId());
    event.getRecurrence().setUntil(start.plusDays(6).toLocalDate());
    Event first = createEvent(event.clone(), creatorId, testuser1Identity, testuser2Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(first, start, start.plusDays(7), ZoneOffset.UTC, 0);
    assertTrue("precondition: a week of dates", occurrences.size() >= 6);
    ZonedDateTime answeredDate = occurrences.get(4).getOccurrence().getId();
    Event answered = agendaEventService.saveEventExceptionalOccurrence(first.getId(), answeredDate);
    agendaEventAttendeeService.sendEventResponse(answered.getId(), inviteeId, EventAttendeeResponse.ACCEPTED);
    restartTransaction();

    Event continuation = agendaEventService.getEventById(first.getId(), ZoneOffset.UTC, creatorId).clone();
    continuation.setId(0);
    continuation.setStart(occurrences.get(3).getStart());
    continuation.setEnd(occurrences.get(3).getEnd());
    continuation.setSummary("renamed by the split");
    Event second = createEvent(continuation, creatorId, testuser1Identity, testuser2Identity);
    Event secondOwn = agendaEventService.saveEventExceptionalOccurrence(second.getId(), answeredDate);
    agendaEventAttendeeService.sendEventResponse(secondOwn.getId(), inviteeId, EventAttendeeResponse.DECLINED);
    restartTransaction();

    List<Long> kept = agendaEventService.moveExceptionalOccurrences(first.getId(),
                                                                    second.getId(),
                                                                    occurrences.get(3).getOccurrence().getId(),
                                                                    creatorId);
    restartTransaction();
    assertEquals(Collections.singletonList(answered.getId()), kept);
    assertNotNull("the continuation's row that carries an answer is kept", agendaEventService.getEventById(secondOwn.getId()));
    assertEquals("with its answer",
                 EventAttendeeResponse.DECLINED,
                 agendaEventAttendeeService.getEventResponse(secondOwn.getId(), null, inviteeId));
    assertNotNull("beside the moved row", agendaEventService.getEventById(answered.getId()));
    assertEquals(EventAttendeeResponse.ACCEPTED, agendaEventAttendeeService.getEventResponse(answered.getId(), null, inviteeId));
  }

  /**
   * The move is guarded like the saves it stands between: the caller needs
   * the right to update both series, the two must be distinct recurring
   * events of one calendar, and a date the continuing series does not produce
   * is dropped as a series change drops it.
   */
  @Test
  public void testMovingTheExceptionalOccurrencesIsGuarded() throws Exception { // NOSONAR
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withNano(0).withHour(9).withMinute(0).withSecond(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    long inviteeId = Long.parseLong(testuser2Identity.getId());

    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setCalendarId(spaceCalendar.getId());
    event.getRecurrence().setUntil(start.plusDays(6).toLocalDate());
    Event first = createEvent(event.clone(), creatorId, testuser1Identity, testuser2Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(first, start, start.plusDays(7), ZoneOffset.UTC, 0);
    Event customised = customiseLocation(first, occurrences.get(4), "a room of its own", creatorId);
    ZonedDateTime splitDate = occurrences.get(3).getOccurrence().getId();

    Event continuation = agendaEventService.getEventById(first.getId(), ZoneOffset.UTC, creatorId).clone();
    continuation.setId(0);
    continuation.setStart(occurrences.get(3).getStart());
    continuation.setEnd(occurrences.get(3).getEnd());
    Event second = createEvent(continuation, creatorId, testuser1Identity, testuser2Identity);
    Event standalone = newEventInstance(start, start.plusHours(1), false);
    standalone.setCalendarId(spaceCalendar.getId());
    standalone.setRecurrence(null);
    Event standaloneEvent = createEvent(standalone, creatorId, testuser1Identity);
    Event elsewhereSeries = createEvent(newEventInstance(start, start.plusHours(1), false), creatorId, testuser1Identity);
    restartTransaction();

    // An invitee may not update either series
    try {
      agendaEventService.moveExceptionalOccurrences(first.getId(), second.getId(), splitDate, inviteeId);
      fail("an invitee may not split a series");
    } catch (IllegalAccessException e) {
      // expected
    }
    // A series and itself, a series and a standalone event, two series of
    // different calendars: nothing a split can join
    for (long target : new long[] { first.getId(), standaloneEvent.getId(), elsewhereSeries.getId() }) {
      try {
        agendaEventService.moveExceptionalOccurrences(first.getId(), target, splitDate, creatorId);
        fail("event " + target + " cannot continue the series");
      } catch (IllegalArgumentException e) {
        assertEquals("agenda.seriesSplit.notAllowed", e.getMessage());
      }
    }
    assertEquals("nothing moved", first.getId(), agendaEventService.getEventById(customised.getId()).getParentId());

    // A continuation whose rule does not produce the customised day — weekly
    // on the split day's weekday, where the customised date is the day after —
    // drops the row, as a series change drops a day its rule no longer
    // produces, and the result says so
    Event weeklyContinuation = agendaEventService.getEventById(second.getId(), ZoneOffset.UTC, creatorId).clone();
    weeklyContinuation.getRecurrence().setType(EventRecurrenceType.WEEKLY);
    weeklyContinuation.getRecurrence().setFrequency(EventRecurrenceFrequency.WEEKLY);
    String splitWeekday = splitDate.withZoneSameInstant(second.getTimeZoneId()).getDayOfWeek().name().substring(0, 2);
    weeklyContinuation.getRecurrence().setByDay(Collections.singletonList(splitWeekday));
    updateSeries(weeklyContinuation, creatorId);
    restartTransaction();
    Event storedContinuation = agendaEventService.getEventById(second.getId());
    ZonedDateTime customisedDay = occurrences.get(4).getOccurrence().getId();
    assertTrue("precondition: the weekly continuation does not produce the customised day ("
        + storedContinuation.getRecurrence().getRrule() + ")",
               agendaEventService.getEventOccurrencesInPeriod(storedContinuation,
                                                              customisedDay.minusDays(1),
                                                              customisedDay.plusDays(1),
                                                              second.getTimeZoneId(),
                                                              0)
                                 .stream()
                                 .noneMatch(o -> o.getOccurrence()
                                                  .getId()
                                                  .withZoneSameInstant(ZoneOffset.UTC)
                                                  .toLocalDate()
                                                  .isEqual(customisedDay.withZoneSameInstant(ZoneOffset.UTC).toLocalDate())));
    List<Long> kept = agendaEventService.moveExceptionalOccurrences(first.getId(), second.getId(), splitDate, creatorId);
    restartTransaction();
    assertNull("a moved date the continuation does not produce is dropped", agendaEventService.getEventById(customised.getId()));
    assertTrue("and the result does not list it", kept.isEmpty());
  }

  /**
   * One date of a series given a room of its own, as the organiser does from
   * the form with "this event only".
   */
  private Event customiseLocation(Event series, Event occurrence, String location, long creatorId) throws Exception {
    Event row = agendaEventService.saveEventExceptionalOccurrence(series.getId(), occurrence.getOccurrence().getId());
    Event rowToUpdate = agendaEventService.getEventById(row.getId(), ZoneOffset.UTC, creatorId).clone();
    rowToUpdate.setLocation(location);
    updateSeries(rowToUpdate, creatorId);
    return agendaEventService.getEventById(row.getId());
  }

  /**
   * A full save of an event as it is, its attendees, conferences and the
   * organiser's own reminders read back and saved unchanged.
   */
  private void updateSeries(Event eventToUpdate, long creatorId) throws Exception {
    agendaEventService.updateEvent(eventToUpdate,
                                   agendaEventAttendeeService.getEventAttendees(eventToUpdate.getId()).getEventAttendees(),
                                   agendaEventConferenceService.getEventConferences(eventToUpdate.getId()),
                                   agendaEventReminderService.getEventReminders(eventToUpdate.getId(), creatorId),
                                   null,
                                   null,
                                   false,
                                   creatorId);
  }

  /**
   * The intent check, one property at a time: a row that differs from its
   * series in exactly one of the properties the merge compares — a cancelled
   * date, moved times, the open flag, the visibility — is kept by a series
   * save. Each row keeps the series' own conferences and the organiser's own
   * reminders, so that nothing but that property tells it apart.
   */
  @Test
  public void testSeriesChangeKeepsADateThatDiffersInOnePropertyOnly() throws Exception { // NOSONAR
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withNano(0).withHour(9).withMinute(0).withSecond(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    java.util.Map<String, java.util.function.Consumer<Event>> cases = new java.util.LinkedHashMap<>();
    cases.put("a cancelled date", row -> row.setStatus(EventStatus.CANCELLED));
    cases.put("a date with moved times", row -> {
      row.setStart(row.getStart().plusHours(2));
      row.setEnd(row.getEnd().plusHours(2));
    });
    cases.put("a date opened on its own", row -> row.setOpen(true));
    cases.put("a date made private on its own", row -> row.setVisibility(EventVisibility.PRIVATE));
    for (java.util.Map.Entry<String, java.util.function.Consumer<Event>> oneCase : cases.entrySet()) {
      Event event = newEventInstance(start, start.plusHours(1), false);
      event.setCalendarId(spaceCalendar.getId());
      Event series = createEvent(event.clone(), creatorId, testuser1Identity, testuser2Identity);
      List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
      assertTrue(occurrences.size() >= 2);
      Event row = agendaEventService.saveEventExceptionalOccurrence(series.getId(), occurrences.get(1).getOccurrence().getId());
      Event rowToUpdate = agendaEventService.getEventById(row.getId(), ZoneOffset.UTC, creatorId).clone();
      oneCase.getValue().accept(rowToUpdate);
      agendaEventService.updateEvent(rowToUpdate,
                                     agendaEventAttendeeService.getEventAttendees(row.getId()).getEventAttendees(),
                                     agendaEventConferenceService.getEventConferences(row.getId()),
                                     agendaEventReminderService.getEventReminders(row.getId(), creatorId),
                                     null,
                                     null,
                                     false,
                                     creatorId);
      restartTransaction();

      saveSeriesSummary(series, "weekly sync", creatorId);

      Event kept = agendaEventService.getEventById(row.getId());
      assertNotNull(oneCase.getKey() + " is kept by a series save", kept);
      assertEquals(oneCase.getKey() + " takes the change made on the series", "weekly sync", kept.getSummary());
    }
  }

  /**
   * The patch entry point drops an inherited row too: a padlock click on the
   * event page is a patch applied to every occurrence, and the rows the
   * reminder job materialised must not survive it any more than a full save.
   */
  @Test
  public void testWholeSeriesPatchDropsTheDatesThatCarryNoUserIntent() throws Exception { // NOSONAR
    ZonedDateTime start = getDate().withNano(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());

    Event event = newEventInstance(start, start, true);
    event.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(event.clone(), creatorId, testuser1Identity, testuser2Identity);
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 2);
    Event inheritedRow = agendaEventService.saveEventExceptionalOccurrence(series.getId(),
                                                                          occurrences.get(1).getOccurrence().getId());
    restartTransaction();

    agendaEventService.updateEventFields(series.getId(), getFields("summary", "weekly sync"), true, false, creatorId);

    assertNull("a row that carries nothing of its own is dropped by a patch applied to every occurrence",
               agendaEventService.getEventById(inheritedRow.getId()));
    assertEquals("weekly sync", agendaEventService.getEventById(series.getId()).getSummary());
  }

  /**
   * A reminder an attendee turned off on one date stays off: the row that
   * records it differs from its series in that reminder alone, so a save of the
   * series by somebody else keeps it, instead of dropping it and letting the
   * reminder job put the reminder back.
   */
  @Test
  public void testReminderTurnedOffOnOneDateSurvivesASeriesChange() throws Exception { // NOSONAR
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).plusDays(3).withNano(0).withHour(9).withMinute(0).withSecond(0);
    long creatorId = Long.parseLong(testuser1Identity.getId());
    long otherAttendeeId = Long.parseLong(testuser2Identity.getId());

    Event event = newEventInstance(start, start.plusHours(1), false);
    event.setCalendarId(spaceCalendar.getId());
    Event series = createEvent(event.clone(), creatorId, testuser1Identity, testuser2Identity);
    // The other attendee has a reminder of their own on the series
    agendaEventReminderService.saveEventReminders(agendaEventService.getEventById(series.getId()),
                                                  Collections.singletonList(new EventReminder(otherAttendeeId, 10, ReminderPeriodType.MINUTE)),
                                                  otherAttendeeId);
    restartTransaction();
    List<Event> occurrences = agendaEventService.getEventOccurrencesInPeriod(series, start, start.plusDays(2), ZoneOffset.UTC, 0);
    assertTrue(occurrences.size() >= 2);
    Event row = agendaEventService.saveEventExceptionalOccurrence(series.getId(), occurrences.get(1).getOccurrence().getId());
    assertFalse("precondition: the row carries the other attendee's reminder",
                agendaEventReminderService.getEventReminders(row.getId(), otherAttendeeId).isEmpty());

    // They turn it off on that date alone
    agendaEventReminderService.saveEventReminders(agendaEventService.getEventById(row.getId()), Collections.emptyList(), otherAttendeeId);
    restartTransaction();
    assertTrue("precondition: off on that date", agendaEventReminderService.getEventReminders(row.getId(), otherAttendeeId).isEmpty());

    // The organiser changes the summary of the series
    saveSeriesSummary(series, "weekly sync", creatorId);

    Event kept = agendaEventService.getEventById(row.getId());
    assertNotNull("a date whose only difference is a reminder turned off is kept", kept);
    assertTrue("and the reminder stays off", agendaEventReminderService.getEventReminders(kept.getId(), otherAttendeeId).isEmpty());
    assertFalse("while the series still carries it",
                agendaEventReminderService.getEventReminders(series.getId(), otherAttendeeId).isEmpty());
    assertEquals("weekly sync", kept.getSummary());
  }

}
