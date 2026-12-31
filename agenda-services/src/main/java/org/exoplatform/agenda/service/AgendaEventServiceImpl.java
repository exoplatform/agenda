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

import java.time.*;
import java.util.*;
import java.util.Map.Entry;
import java.util.function.LongPredicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;

import org.exoplatform.agenda.constant.*;
import org.exoplatform.agenda.exception.AgendaException;
import org.exoplatform.agenda.exception.AgendaExceptionType;
import org.exoplatform.agenda.exception.CapacityBelowAcceptedException;
import org.exoplatform.agenda.model.CalendarEditorChange;
import org.exoplatform.agenda.model.*;
import org.exoplatform.agenda.model.Calendar;
import org.exoplatform.agenda.search.AgendaSearchConnector;
import org.exoplatform.agenda.storage.AgendaEventStorage;
import org.exoplatform.agenda.util.AgendaDateUtils;
import org.exoplatform.agenda.util.DecideContext;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.commons.exception.ObjectNotFoundException;
import org.exoplatform.services.listener.ListenerService;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.identity.provider.OrganizationIdentityProvider;
import org.exoplatform.social.core.manager.IdentityManager;
import org.exoplatform.social.core.space.spi.SpaceService;
import org.exoplatform.social.metadata.MetadataService;
import org.exoplatform.social.metadata.model.MetadataItem;
import org.exoplatform.social.metadata.model.MetadataObject;

import static org.exoplatform.agenda.util.Utils.*;
import static org.exoplatform.agenda.util.Utils.EVENT_METADATA_KEY;

public class AgendaEventServiceImpl implements AgendaEventService {

  /**
   * How many dates its reader may not see a search passes over, all its series
   * together. Past it, a series whose next date is refused is left out.
   */
  private static final int MAX_REFUSED_DATES = 20;

  /**
   * How many more pages of the index a search reads to complete its first one.
   */
  private static final int MAX_COMPLETING_READS = 3;

  private static final Log             LOG                                = ExoLogger.getLogger(AgendaEventServiceImpl.class);

  private static final String          CAPACITY_FIELD                     = "capacity";

  private static final String          CAPACITY_INVALID                   = "agenda.capacity.invalid";

  private static final String          CAPACITY_NOT_ALLOWED               = "agenda.capacity.notAllowed";

  private static final String          CAPACITY_CLOSE_NEEDS_CONFIRMATION  = "agenda.capacity.closeNeedsConfirmation";

  private static final String          SERIES_SPLIT_NOT_ALLOWED           = "agenda.seriesSplit.notAllowed";

  private AgendaCalendarService        agendaCalendarService;

  private AgendaEventAttendeeService   attendeeService;

  private AgendaEventConferenceService conferenceService;

  private AgendaEventReminderService   reminderService;

  private AgendaRemoteEventService     remoteEventService;

  private AgendaEventDatePollService   datePollService;

  private AgendaEventStorage           agendaEventStorage;

  private AgendaSearchConnector        agendaSearchConnector;

  private IdentityManager              identityManager;

  private SpaceService                 spaceService;

  private ListenerService              listenerService;

  private MetadataService              metadataService;

  private CalendarShareAccess          calendarShareAccess = new CalendarShareAccess();

  private CalendarSubscriptionAccess   calendarSubscriptionAccess = new CalendarSubscriptionAccess();

  private DecideSteps                  decideSteps;

  public AgendaEventServiceImpl(AgendaCalendarService agendaCalendarService,
                                AgendaEventAttendeeService attendeeService,
                                AgendaEventConferenceService conferenceService,
                                AgendaEventReminderService reminderService,
                                AgendaRemoteEventService remoteEventService,
                                AgendaEventDatePollService datePollService,
                                AgendaSearchConnector agendaSearchConnector,
                                AgendaEventStorage agendaEventStorage,
                                IdentityManager identityManager,
                                SpaceService spaceService,
                                ListenerService listenerService,
                                MetadataService metadataService) {
    this.agendaCalendarService = agendaCalendarService;
    this.attendeeService = attendeeService;
    this.conferenceService = conferenceService;
    this.reminderService = reminderService;
    this.remoteEventService = remoteEventService;
    this.datePollService = datePollService;
    this.agendaEventStorage = agendaEventStorage;
    this.agendaSearchConnector = agendaSearchConnector;
    this.identityManager = identityManager;
    this.spaceService = spaceService;
    this.listenerService = listenerService;
    this.metadataService = metadataService;
    this.decideSteps = new DecideSteps(agendaEventStorage);
  }

  /**
   * Replaces how calendar shares are looked up, for tests: the default
   * resolves the share service from the container on first use.
   *
   * @param calendarShareAccess the lookup
   */
  public void setCalendarShareAccess(CalendarShareAccess calendarShareAccess) {
    this.calendarShareAccess = calendarShareAccess;
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public Event getEventById(long eventId, ZoneId timeZone, long userIdentityId) throws IllegalAccessException {
    Event event = agendaEventStorage.getEventById(eventId);
    if (event == null) {
      return null;
    }

    EventAccess access = getEventAccess(event, userIdentityId);
    if (access != EventAccess.NONE) {
      adjustEventDatesForRead(event, timeZone);
      boolean isEventAttendee = attendeeService.isEventAttendee(getEventIdOrParentId(event), userIdentityId);
      event.setAcl(permissionOf(event, userIdentityId, isEventAttendee));
      return maskForAccess(event, access);
    } else {
      throw new IllegalAccessException("User with identity id " + userIdentityId + "is not allowed to access event with id "
          + eventId);
    }
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public Event getEventById(long eventId) {
    return agendaEventStorage.getEventById(eventId);
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public Event getEventOccurrence(long parentEventId,
                                  ZonedDateTime occurrenceId,
                                  ZoneId timeZone,
                                  long userIdentityId) throws IllegalAccessException {
    Event recurrentEvent = agendaEventStorage.getEventById(parentEventId);
    if (recurrentEvent == null) {
      return null;
    }
    Event exceptionalOccurrenceEvent = agendaEventStorage.findExceptionalOccurrence(recurrentEvent, occurrenceId);
    return readOccurrence(recurrentEvent,
                          exceptionalOccurrenceEvent,
                          occurrenceId,
                          timeZone,
                          userIdentityId,
                          eventId -> attendeeService.isEventAttendee(eventId, userIdentityId));
  }

  /**
   * Reads one date of a series as a user may see it.
   *
   * @param recurrentEvent the series, as stored
   * @param exceptionalOccurrenceEvent the row of the date, null when it has
   *          none; it becomes the date returned
   * @param occurrenceId the date's occurrence id
   * @param timeZone the time zone the date is read in
   * @param userIdentityId {@link Identity} identifier of the user
   * @param isInvitee whether the user is invited to an event, by its id
   * @return the date, masked when the user may only see it as busy time; null
   *         when the series doesn't give it
   * @throws IllegalAccessException when the user may not see that date
   */
  private Event readOccurrence(Event recurrentEvent,
                               Event exceptionalOccurrenceEvent,
                               ZonedDateTime occurrenceId,
                               ZoneId timeZone,
                               long userIdentityId,
                               LongPredicate isInvitee) throws IllegalAccessException {
    // Access is read on the event actually served, before anything else is
    // computed: a stored exceptional occurrence through its own row (its own
    // attendee list), a computed occurrence through the parent it inherits
    // everything from. The same access masks what is served below.
    Event servedEvent = exceptionalOccurrenceEvent == null ? recurrentEvent : exceptionalOccurrenceEvent;
    EventAccess access = getEventAccess(servedEvent, userIdentityId, isInvitee);
    if (access == EventAccess.NONE) {
      throw new IllegalAccessException("User with identity id " + userIdentityId + " is not allowed to access event with id "
          + servedEvent.getId());
    }

    if (recurrentEvent.getRecurrence() == null) {
      throw new IllegalStateException("Event with id " + recurrentEvent.getId() + " is not a recurrent event");
    }

    Event event = null;

    if (exceptionalOccurrenceEvent != null) {
      event = exceptionalOccurrenceEvent;
    } else {
      List<Event> occurrences;
      if (Utils.hasSeveralDatesADay(recurrentEvent.getRecurrence())) {
        // The day asked bounds them, never a count: the date asked may be the
        // last of its day
        LocalDate day = Utils.getSeriesDate(recurrentEvent, occurrenceId);
        occurrences = Utils.getOccurrences(recurrentEvent, day, day, 0);
      } else {
        occurrences = Utils.getOccurrences(recurrentEvent,
                                           occurrenceId.toLocalDate().minusDays(1),
                                           occurrenceId.toLocalDate().plusDays(1),
                                           3);
      }
      ZonedDateTime occurrenceIdUTC = occurrenceId.withZoneSameInstant(ZoneOffset.UTC);
      event = occurrences.stream()
                         .filter(occ -> occ.getOccurrence()
                                           .getId()
                                           .withZoneSameInstant(ZoneOffset.UTC)
                                           .equals(occurrenceIdUTC))
                         .findFirst()
                         .orElse(null);
      if (event == null) {
        // the same date written otherwise, such as the local midnight of an
        // all-day date: read as the row lookup above reads it
        event = occurrences.stream()
                           .filter(occ -> Utils.isSameSeriesDate(recurrentEvent, occ.getOccurrence().getId(), occurrenceId))
                           .findFirst()
                           .orElse(null);
      }
      if (event == null) {
        event = occurrences.stream()
                           .filter(occ -> occ.getOccurrence()
                                             .getId()
                                             .withZoneSameInstant(ZoneOffset.UTC)
                                             .toLocalDate()
                                             .equals(occurrenceIdUTC.toLocalDate()))
                           .findFirst()
                           .orElse(null);
      }
    }

    if (event != null) {
      adjustEventDatesForRead(event, timeZone);
      boolean isEventAttendee = isInvitee.test(getEventIdOrParentId(event));
      event.setAcl(permissionOf(event, userIdentityId, isEventAttendee, isInvitee));
      event = maskForAccess(event, access);
    }
    return event;
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public List<Event> getExceptionalOccurrenceEvents(long parentEventId,
                                                    ZoneId timeZone,
                                                    long userIdentityId) throws IllegalAccessException {
    Event parentEvent = agendaEventStorage.getEventById(parentEventId);
    if (parentEvent == null) {
      return Collections.emptyList();
    }
    if (!canAccessEvent(parentEvent, userIdentityId)) {
      throw new IllegalAccessException("User " + userIdentityId + "is not allowed to access event with id " + parentEventId);
    }
    List<Long> exceptionalOccurenceIds = agendaEventStorage.getExceptionalOccurenceIds(parentEventId);
    return exceptionalOccurenceIds.stream()
                                  .map(eventId -> {
                                    try {
                                      return this.getEventById(eventId, timeZone, userIdentityId);
                                    } catch (IllegalAccessException e) {
                                      // Allow to user to access other
                                      // exceptional events
                                      LOG.debug("User is not allowed to access exceptional event {}. Ignore retrieving this exceptional event",
                                                eventId,
                                                e);
                                      return null;
                                    }
                                  })
                                  .filter(event -> event != null)
                                  .collect(Collectors.toList());
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public List<Event> getOccurrencesLostByChange(long seriesId,
                                                ZonedDateTime start,
                                                ZonedDateTime end,
                                                EventRecurrence recurrence,
                                                long userIdentityId) throws IllegalAccessException, ObjectNotFoundException {
    Event series = agendaEventStorage.getEventById(seriesId);
    if (series == null) {
      throw new ObjectNotFoundException("Event with id " + seriesId + " is not found");
    }
    if (!canUpdateEvent(series, userIdentityId)) {
      throw new IllegalAccessException("User " + userIdentityId + " is not allowed to update event with id " + seriesId);
    }
    if (series.getRecurrence() == null) {
      return Collections.emptyList();
    }
    Event changed = series.clone();
    changed.setStart(start == null ? series.getStart() : start);
    changed.setEnd(end == null ? series.getEnd() : end);
    // A start given alone moves the day the rule names, as the save does
    changed.setRecurrence(ObjectUtils.firstNonNull(recurrence, Utils.getRecurrenceMovedTo(series, start), series.getRecurrence()));
    if (!datesOrRuleChanged(series, changed)) {
      return Collections.emptyList();
    }
    // The save's own two rules: the date is no longer produced, and its row
    // carries something of its own
    List<Event> dropped = readExceptionalOccurrences(seriesId).stream()
                                                              .filter(row -> row.getStatus() != EventStatus.CANCELLED
                                                                  && row.getOccurrence() != null
                                                                  && row.getOccurrence().getId() != null
                                                                  && getDateStillProduced(series,
                                                                                          changed,
                                                                                          row.getOccurrence().getId(),
                                                                                          List.of()) == null)
                                                              .toList();
    if (dropped.isEmpty()) {
      return dropped;
    }
    OccurrenceLists seriesLists = readOccurrenceLists(seriesId);
    return dropped.stream()
                  .filter(row -> carriesUserIntent(row,
                                                   series,
                                                   row.getOccurrence().getId(),
                                                   readOccurrenceLists(row.getId()),
                                                   seriesLists))
                  .toList();
  }

  /**
   * @param eventId a series, or one of its stored dates
   * @return its attendees, conferences and reminders as stored
   */
  private OccurrenceLists readOccurrenceLists(long eventId) {
    return new OccurrenceLists(attendeeService.getEventAttendees(eventId).getEventAttendees(),
                               conferenceService.getEventConferences(eventId),
                               reminderService.getEventReminders(eventId));
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public Event getExceptionalOccurrenceEvent(long eventId, ZonedDateTime occurrenceId) {
    Event series = agendaEventStorage.getEventById(eventId);
    return series == null ? null : agendaEventStorage.findExceptionalOccurrence(series, occurrenceId);
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public Event createEvent(Event event,
                           List<EventAttendee> attendees,
                           List<EventConference> conferences,
                           List<EventReminder> reminders,
                           List<EventDateOption> dateOptions,
                           RemoteEvent remoteEvent,
                           boolean sendInvitation,
                           boolean confirmClose,
                           long userIdentityId) throws IllegalAccessException, AgendaException {
    if (userIdentityId <= 0) {
      throw new IllegalArgumentException("userIdentityId is mandatory");
    }
    if (event == null) {
      throw new IllegalArgumentException("Event is mandatory");
    }
    if (event.getId() > 0) {
      throw new IllegalArgumentException("Event id must be null");
    }
    long calendarId = event.getCalendarId();
    if (calendarId <= 0) {
      throw new IllegalArgumentException("Event calendar id must be positive");
    }

    // Ensure that dateOptions is modifiable
    if (dateOptions != null) {
      dateOptions = new ArrayList<>(dateOptions);

      checkAndComputeDateOptions(event, dateOptions);
    }
    if (event.getStart() == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_START_DATE_MANDATORY);
    }
    if (event.getEnd() == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_END_DATE_MANDATORY);
    }
    if (event.getStart().isAfter(event.getEnd())) {
      throw new AgendaException(AgendaExceptionType.EVENT_START_DATE_BEFORE_END_DATE);
    }
    if (event.getAvailability() == null) {
      event.setAvailability(EventAvailability.DEFAULT);
    }
    if (event.getVisibility() == null) {
      event.setVisibility(EventVisibility.DEFAULT);
    }
    if (event.getStatus() == null) {
      event.setStatus(EventStatus.CONFIRMED);
    }
    EventRecurrence recurrence = event.getRecurrence();
    if (recurrence != null) {
      if (recurrence.getFrequency() == null) {
        throw new AgendaException(AgendaExceptionType.EVENT_RECURRENCE_FREQUENCY_MANDATORY);
      }
      if (recurrence.getInterval() <= 0) {
        throw new AgendaException(AgendaExceptionType.EVENT_RECURRENCE_INTERVAL_MANDATORY);
      }
    }
    checkCapacityValue(event.getCapacity());

    Identity userIdentity = identityManager.getIdentity(String.valueOf(userIdentityId));
    if (userIdentity == null) {
      throw new IllegalAccessException("User '" + userIdentityId + "' doesn't exist");
    }

    Calendar calendar = agendaCalendarService.getCalendarById(calendarId);
    if (calendar == null) {
      throw new AgendaException(AgendaExceptionType.CALENDAR_NOT_FOUND);
    }

    Event parentEvent = null;
    if (event.getParentId() > 0) {
      parentEvent = agendaEventStorage.getEventById(event.getParentId());
      if (parentEvent == null) {
        throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
      }
    }

    checkCanCreateEvent(event, parentEvent, calendar, userIdentityId);
    // Before the event is written, so that a refused link leaves nothing behind
    checkConferenceUrls(conferences);

    EventOccurrence occurrence = event.getOccurrence();
    if (occurrence != null && occurrence.getId() != null) {
      event.setRecurrence(null);
    }

    if (parentEvent != null && occurrence != null && occurrence.getId() != null) {
      // "This occurrence only" saved on a date that had no row of its own when
      // the form was opened: decided under the lock of the series, so that a
      // row the date got meanwhile, from the reminder job or an answer, is
      // updated instead of doubled
      long seriesId = parentEvent.getId();
      List<EventDateOption> eventDateOptions = dateOptions;
      try {
        return decideSteps.<Event, IllegalAccessException, AgendaException> decide(DecideSteps.targetOfSeries(seriesId),
                                                                                   () -> writeDateOfSeries(seriesId,
                                                                                                           event,
                                                                                                           attendees,
                                                                                                           conferences,
                                                                                                           reminders,
                                                                                                           eventDateOptions,
                                                                                                           remoteEvent,
                                                                                                           sendInvitation,
                                                                                                           confirmClose,
                                                                                                           userIdentityId,
                                                                                                           calendar));
      } catch (ResolveAgainException e) {
        throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
      }
    }
    return writeNewEvent(event,
                         attendees,
                         conferences,
                         reminders,
                         dateOptions,
                         remoteEvent,
                         sendInvitation,
                         userIdentityId,
                         calendar,
                         parentEvent);
  }

  private Event writeDateOfSeries(long seriesId,
                                  Event event,
                                  List<EventAttendee> attendees,
                                  List<EventConference> conferences,
                                  List<EventReminder> reminders,
                                  List<EventDateOption> dateOptions,
                                  RemoteEvent remoteEvent,
                                  boolean sendInvitation,
                                  boolean confirmClose,
                                  long userIdentityId,
                                  Calendar calendar) throws IllegalAccessException, AgendaException {
    // The date is matched with the series as locked: its zone and its all-day
    // flag decide which row is the date's
    Event lockedSeries = agendaEventStorage.getEventById(seriesId);
    if (lockedSeries == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
    }
    ZonedDateTime occurrenceId = Utils.getOccurrenceId(lockedSeries.isAllDay(),
                                                       event.getOccurrence().getId(),
                                                       lockedSeries.getTimeZoneId());
    Event existingOccurrence = agendaEventStorage.findExceptionalOccurrence(lockedSeries, occurrenceId);
    if (existingOccurrence == null && isExceptionalOccurrenceOf(event, lockedSeries)) {
      // One of the series' dates saved alone for the first time: its row is
      // first the series' copy at that date, as when somebody answers that
      // date alone, its attendees' answers, seats and waiting list included,
      // and the save then changes it as it changes a date that already has
      // one. Created by the save instead, the row would start every answer
      // over but the saver's (AgendaReplyOnSaveListener), giving a waiting
      // saver the seat of somebody seated there
      existingOccurrence = findOrCreateEventExceptionalOccurrence(seriesId, occurrenceId);
      if (attendees == null || attendees.isEmpty()) {
        // Named by no attendee, the date keeps the ones the series has there
        attendees = attendeeService.getEventAttendees(existingOccurrence.getId()).getEventAttendees();
      }
    }
    if (existingOccurrence == null) {
      markMovedWhenSavedAtOtherDates(lockedSeries, event, occurrenceId);
      return writeNewEvent(event,
                           attendees,
                           conferences,
                           reminders,
                           dateOptions,
                           remoteEvent,
                           sendInvitation,
                           userIdentityId,
                           calendar,
                           lockedSeries);
    }
    event.setId(existingOccurrence.getId());
    // The row's own identifier, not the posted one, which may name the date in
    // another form: a reader matches the date by it before and after the save
    event.getOccurrence().setId(existingOccurrence.getOccurrence().getId());
    return updateEvent(event, attendees, conferences, reminders, dateOptions, remoteEvent, sendInvitation, confirmClose, userIdentityId);
  }

  /**
   * Marks a date of a series saved alone for the first time as moved when the
   * dates posted are not the ones its series gives it (under an identifier its
   * rule gives no date for, the dates the seat rule reads an unmarked row at),
   * as the update of a stored row marks a move: the mark is what every reader
   * of a row's dates relies on (the seat rule and the capacity report through
   * {@link SeriesDates}, the propagation of a series change, the user's intent
   * on a series rewrite), and a date created at other dates is a moved date
   * from its first save on. Compared as written: the posted dates adjusted as
   * the creation adjusts them, against the date the series' rule gives, read
   * in the series' zone and adjusted the same way.
   * <p>
   * An update differs under an identifier the rule gives no date for: the row
   * then keeps its mark at any dates ({@link #isAtDatesOfSeries}).
   *
   * @param lockedSeries the series, as locked
   * @param event the date as posted, whose occurrence is marked
   * @param occurrenceId the date's identifier, normalised on the series
   */
  private void markMovedWhenSavedAtOtherDates(Event lockedSeries, Event event, ZonedDateTime occurrenceId) {
    Event atSeriesDates = dateOfRule(lockedSeries, occurrenceId);
    if (atSeriesDates == null) {
      return;
    }
    if (!hasSameDates(atSeriesDates, event)) {
      event.getOccurrence().setDatesModified(true);
    }
  }

  /**
   * Marks a stored date of a series as moved, or not, before an update writes
   * it. A save that leaves its dates alone keeps the mark of the stored row,
   * which the REST payload does not carry. A save that changes them marks it,
   * unless it puts the date back at the dates its series gives it: it is then a
   * date like the others, which follows the next change of the series. The
   * dates of a poll are a range its choice replaces, so they never unmark one.
   *
   * @param storedEvent the event as stored
   * @param eventToUpdate the event to write, whose occurrence is marked, if any
   * @param datesChanged whether this save changes the event's dates
   */
  private void markDatesOfOccurrence(Event storedEvent, Event eventToUpdate, boolean datesChanged) {
    EventOccurrence occurrence = eventToUpdate.getOccurrence();
    if (occurrence == null) {
      return;
    }
    if (datesChanged) {
      occurrence.setDatesModified(eventToUpdate.getStatus() == EventStatus.TENTATIVE || !isAtDatesOfSeries(eventToUpdate));
    } else if (storedEvent.getOccurrence() != null && storedEvent.getOccurrence().isDatesModified()) {
      occurrence.setDatesModified(true);
    }
  }

  /**
   * Whether a date of a series is at the dates the series' rule gives it.
   *
   * @param event the date, with its occurrence
   * @return false as well when its parent is gone or is no series, and when the
   *         rule gives no date for its identifier
   */
  private boolean isAtDatesOfSeries(Event event) {
    Event series = agendaEventStorage.getEventById(event.getParentId());
    if (series == null || event.getOccurrence().getId() == null) {
      return false;
    }
    Event atSeriesDates = dateGivenByRule(series,
                                          Utils.getOccurrenceId(series.isAllDay(),
                                                                event.getOccurrence().getId(),
                                                                series.getTimeZoneId()));
    return atSeriesDates != null && hasSameDates(atSeriesDates, event);
  }

  /**
   * Whether an event is at the dates of its series, both compared as written.
   *
   * @param atSeriesDates the date the series' rule gives, adjusted here
   * @param event the event compared, left as it is
   * @return whether both start and end together, all day or not alike
   */
  private boolean hasSameDates(Event atSeriesDates, Event event) {
    Event written = event.clone();
    adjustEventDatesForWrite(written);
    adjustEventDatesForWrite(atSeriesDates);
    return atSeriesDates.isAllDay() == event.isAllDay()
        && isSameInstant(atSeriesDates.getStart(), written.getStart())
        && isSameInstant(atSeriesDates.getEnd(), written.getEnd());
  }

  /**
   * The date of a series its rule gives for an occurrence id, as the rule
   * computes it in the series' zone, the reading {@link SeriesDates} relies
   * on: the id's UTC fields name another day where the series' local start
   * falls on another UTC day.
   *
   * @param series the series
   * @param occurrenceId the date's identifier, normalised on the series
   * @return the rule's date, or the dates an unmarked row is read at when the
   *         rule gives none for the identifier; null when the parent is no
   *         series (a date posted on an event with no rule)
   */
  private Event dateOfRule(Event series, ZonedDateTime occurrenceId) {
    if (series.getRecurrence() == null) {
      return null;
    }
    Event date = dateGivenByRule(series, occurrenceId);
    return date == null ? dateReadUnmarked(series, occurrenceId) : date;
  }

  /**
   * The date a series' rule gives for an occurrence id. An all-day date ends
   * after the series' whole number of days: the rule ends it the series' length
   * in seconds after its start, which is another day where the zone's offset
   * changes in between.
   *
   * @param series the series
   * @param occurrenceId the date's identifier, normalised on the series
   * @return the rule's date; null when the rule gives none for the identifier,
   *         or when the event has no rule
   */
  private Event dateGivenByRule(Event series, ZonedDateTime occurrenceId) {
    if (series.getRecurrence() == null) {
      return null;
    }
    LocalDate day = Utils.getSeriesDate(series, occurrenceId);
    Event date = Utils.getOccurrences(series, day.minusDays(1), day.plusDays(1), 0)
                      .stream()
                      .filter(given -> Utils.isSameSeriesDate(series, given.getOccurrence().getId(), occurrenceId))
                      .findFirst()
                      .orElse(null);
    if (date != null && series.isAllDay()) {
      date.setEnd(dateReadUnmarked(series, occurrenceId).getEnd());
    }
    return date;
  }

  /**
   * The dates an unmarked row of a series is read at under an identifier its
   * rule gives no date for (a day it does not give; on a series with several
   * dates a day, any instant that is none of its dates), as
   * {@link SeriesDates} reads it for the seat rule: its identifier for the
   * series' length on a series with several dates a day, else the series' time
   * of day on the identifier's day for its length, or all day for its days.
   *
   * @param series the series
   * @param occurrenceId the date's identifier, normalised on the series
   * @return the dates an unmarked row of that identifier is read at
   */
  private Event dateReadUnmarked(Event series, ZonedDateTime occurrenceId) {
    ZoneId zone = series.getTimeZoneId() == null ? ZoneOffset.UTC : series.getTimeZoneId();
    Duration length = Duration.between(series.getStart(), series.getEnd());
    Event date = series.clone();
    if (!series.isAllDay() && Utils.hasSeveralDatesADay(series.getRecurrence())) {
      date.setStart(occurrenceId.withZoneSameInstant(zone));
      date.setEnd(occurrenceId.withZoneSameInstant(zone).plus(length));
      return date;
    }
    LocalDate day = Utils.getSeriesDate(series, occurrenceId);
    if (series.isAllDay()) {
      long days = Math.max(1, Math.round(length.getSeconds() / (double) Duration.ofDays(1).getSeconds()));
      date.setStart(day.atStartOfDay(zone));
      date.setEnd(day.plusDays(days).atStartOfDay(zone).minusSeconds(1));
    } else {
      ZonedDateTime start = day.atTime(series.getStart().withZoneSameInstant(zone).toLocalTime()).atZone(zone);
      date.setStart(start);
      date.setEnd(start.plus(length));
    }
    return date;
  }

  private Event writeNewEvent(Event event,
                              List<EventAttendee> attendees,
                              List<EventConference> conferences,
                              List<EventReminder> reminders,
                              List<EventDateOption> dateOptions,
                              RemoteEvent remoteEvent,
                              boolean sendInvitation,
                              long userIdentityId,
                              Calendar calendar,
                              Event parentEvent) throws IllegalAccessException, AgendaException {
    long calendarId = event.getCalendarId();
    adjustEventDatesForWrite(event);

    Event eventToCreate = new Event(0,
                                    event.getParentId(),
                                    calendarId,
                                    userIdentityId,
                                    0,
                                    ZonedDateTime.now(),
                                    null,
                                    event.getSummary(),
                                    event.getDescription(),
                                    event.getLocation(),
                                    event.getColor(),
                                    event.getTimeZoneId(),
                                    event.getStart(),
                                    event.getEnd(),
                                    event.isAllDay(),
                                    event.getAvailability(),
                                    event.getVisibility(),
                                    event.getStatus(),
                                    event.getRecurrence(),
                                    event.getOccurrence(),
                                    null,
                                    event.isAllowAttendeeToUpdate(),
                                    event.isAllowAttendeeToInvite());
    // 'open' is not part of the positional constructor above: set it explicitly
    // or it is silently lost. Absent on the wire means locked at creation. The
    // invariant (canBeOpen) is enforced here, not only by the UI hiding the
    // padlock: a date poll, a personal calendar event and an event whose
    // participants may modify it or invite are never open; asked together with
    // such a permission, the flag yields and the permission is kept. The
    // form's "this occurrence only" takes this path only for a date its series
    // does not give, or a date of a series with several dates a day that has
    // no row yet, which writeDateOfSeries cannot tell from the first: the
    // padlock posted for that date is what the new row carries, its own from
    // then on (US06).
    // The status read is the one checkAndComputeDateOptions just derived from
    // the date options.
    eventToCreate.setOpen(Boolean.TRUE.equals(event.getOpen())
        && canBeOpen(eventToCreate, calendar));
    // An open event never holds a person from outside the platform: unlike
    // the invariant above, the flag does not yield, the creation is refused.
    // A date of a series given no list takes the series' attendees for it
    if (Boolean.TRUE.equals(eventToCreate.getOpen())
        && Utils.holdsExternalGuest(identityManager,
                                    attendees != null && !attendees.isEmpty() ? attendees
                                                                             : inheritedSeriesAttendees(eventToCreate,
                                                                                                        event,
                                                                                                        parentEvent))) {
      throw new IllegalArgumentException(Utils.EXTERNAL_GUEST_NOT_ALLOWED);
    }
    // The limit follows the flag: not stated, or asked on an event that may
    // have none, it is no limit. No floor applies: the attendees saved below
    // hold no Yes yet but the creator's, which takes its seat through the
    // seat rule. A date of a series that takes the series' attendees takes
    // their answers too, but the creation broadcast below starts them over,
    // the creator's aside (AgendaReplyOnSaveListener), so nobody waits there
    eventToCreate.setCapacity(canHaveCapacity(eventToCreate, calendar) ? SeatRule.capacityOf(event) : 0);

    Event createdEvent = agendaEventStorage.createEvent(eventToCreate);
    createOrUpdateEventProperties(event.getParameters(), createdEvent);
    long eventId = createdEvent.getId();

    createdEvent = readCreatedEvent(eventId, event.getTimeZoneId(), userIdentityId);

    AgendaEventModification eventModifications =
                                               new AgendaEventModification(eventId,
                                                                           createdEvent.getCalendarId(),
                                                                           userIdentityId,
                                                                           Collections.singleton(AgendaEventModificationType.ADDED));

    if (conferences != null && !conferences.isEmpty()) {
      conferenceService.saveEventConferences(eventId, conferences);
    }
    if (dateOptions != null && !dateOptions.isEmpty()) {
      datePollService.createEventPoll(eventId, dateOptions, userIdentityId);
    }
    if (reminders != null) {
      reminderService.saveEventReminders(createdEvent, reminders, userIdentityId);
    }
    if (remoteEvent != null) {
      remoteEvent.setIdentityId(userIdentityId);
      remoteEvent.setEventId(createdEvent.getId());
      remoteEventService.saveRemoteEvent(remoteEvent);
    }
    if (attendees != null && !attendees.isEmpty()) {
      attendeeService.saveEventAttendees(createdEvent,
                                         attendees,
                                         userIdentityId,
                                         sendInvitation,
                                         false,
                                         eventModifications);
    } else {
      inheritSeriesAttendees(createdEvent, event, parentEvent);
    }

    if (createdEvent.getStatus() == EventStatus.TENTATIVE) {
      Utils.broadcastEvent(listenerService, Utils.POST_CREATE_AGENDA_EVENT_POLL, eventModifications, null);
    } else if (createdEvent.getStatus() == EventStatus.CONFIRMED) {
      Utils.broadcastEvent(listenerService, Utils.POST_CREATE_AGENDA_EVENT_EVENT, eventModifications, null);
    } else if (createdEvent.getStatus() == EventStatus.CANCELLED) {
      Utils.broadcastEvent(listenerService, Utils.POST_DELETE_AGENDA_EVENT_EVENT, eventModifications, null);
    }
    notifyOwnerOfEditorChange(createdEvent,
                              userIdentityId,
                              CalendarEditorChangeKind.ADDED,
                              writeRightOf(createdEvent, userIdentityId));
    return createdEvent;
  }

  /**
   * Reads back the row {@link #createEvent} has just written, the way
   * {@link #getEventById(long, ZoneId, long)} reads any event — storage read,
   * dates adjusted to the reader's zone, {@code acl} stamped on it, rendered
   * through {@link Utils#maskForAccess(Event, EventAccess)} — but
   * <b>without asking the read ACL again</b> (EXO-90408).
   * <p>
   * Asking it here is a second ruling on a different question. The write has
   * already been decided a few lines earlier by {@code checkCanCreateEvent},
   * from the payload; the read ACL is then asked of a row the payload has
   * <b>not been fully applied to</b> — attendees, reminders and conferences are
   * all stored after this point. An exceptional occurrence created by somebody
   * who may update the series but cannot see the calendar it is filed in
   * (EXO-90382) therefore carries no attendee row at this instant,
   * {@link #getEventAccess(Event, long)} answers {@link EventAccess#NONE}, and
   * the creator is refused the event they were just allowed to create. The row
   * is committed regardless — the transaction is the storage's, not this
   * method's — so the caller gets a 401 on a successful write, and the
   * occurrence is left with no attendee at all: invisible to every
   * attendee-keyed listing, while
   * {@code AgendaEvent.getExceptionalOccurenceIdsByPeriod} matches it on its
   * parent and on its occurrence identifier falling in the window being read,
   * so {@code filterExceptionalEvents} takes that date out of the series for
   * every reader, the organiser included.
   * <p>
   * The event is rendered as {@link EventAccess#FULL}: the only reader here is
   * the creator, on the row they have just been allowed to create, so nothing
   * is masked. The call is kept so the access is stamped on the returned event
   * exactly as every other read path stamps it.
   * <p>
   * <b>The one cost, stated</b>: the {@code acl} stamped here is computed
   * before the attendees exist, so for a creator whom this very payload admits
   * as an attendee, {@code canEdit} and {@code isEventAttendee} come back
   * false on the returned object. No caller reads them today — the REST layer
   * re-reads the event before answering, the two MCP-side tools
   * ({@code AgendaEventMcpTool} and the enterprise {@code AgendaEventAiTool})
   * read the dates and the masking flag, and {@code caldav-integration} reads
   * the identifier — but a
   * caller that did would read them stale.
   *
   * @param eventId identifier of the row just created
   * @param timeZone the zone the dates are read in, may be null
   * @param userIdentityId identity identifier of the creator
   * @return the created event read in full. The null branch mirrors
   *         {@link #getEventById(long, ZoneId, long)} and is unreachable from
   *         the only caller, which reads back a row it created two statements
   *         earlier in the same transaction — {@code createEvent} dereferences
   *         the result without a guard, and should not grow one on the
   *         strength of this signature
   */
  private Event readCreatedEvent(long eventId, ZoneId timeZone, long userIdentityId) {
    Event event = agendaEventStorage.getEventById(eventId);
    if (event == null) {
      return null;
    }
    adjustEventDatesForRead(event, timeZone);
    boolean isEventAttendee = attendeeService.isEventAttendee(getEventIdOrParentId(event), userIdentityId);
    event.setAcl(permissionOf(event, userIdentityId, isEventAttendee));
    return maskForAccess(event, EventAccess.FULL);
  }

  /**
   * Gives a freshly created exceptional occurrence the attendees its series
   * carries for that date, when the payload that created it named none
   * (EXO-90408).
   * <p>
   * The invariant is not new: it is the one
   * {@link #saveEventExceptionalOccurrence(long, ZonedDateTime)} already keeps
   * when it detaches one date of a series, by copying the parent's attendees
   * for that occurrence and handing them to
   * {@link #createEventExceptionalOccurrence}. An occurrence created through
   * {@link #createEvent} is the same object made by the other door, so it owes
   * the same thing. Without it the row is an orphan: nobody is invited to it,
   * so no attendee-keyed listing returns it, while
   * {@code AgendaEvent.getExceptionalOccurenceIdsByPeriod} matches it on its
   * parent and on its occurrence identifier falling in the window being read —
   * so {@code filterExceptionalEvents} removes that date from the series for
   * everyone and nothing replaces it. The date simply
   * disappears from the organiser's and the invitees' calendars.
   * <p>
   * The same mechanism is reused deliberately —
   * {@link AgendaEventAttendeeService#getEventAttendees(long)} filtered to the
   * occurrence, then {@link #cleanupAttendeeIds(List)} so the rows are created
   * against the occurrence rather than updated on the series — and it is
   * called with the same arguments
   * {@link #createEventExceptionalOccurrence} uses: <b>no creator</b> and
   * <b>no invitation</b>.
   * <p>
   * No invitation is the consequential one, and it holds end to end: the
   * notification plugins are dispatched from
   * {@code AgendaEventAttendeeServiceImpl.sendInvitations}, which
   * {@code processSendingInvitation} only reaches when that flag is true. These
   * people were invited to the series by whoever organised it and are not
   * being invited to anything new, so no mail leaves on this path. That also
   * keeps it clear of the invitation mail's ICS attachment
   * ({@code AgendaTemplateBuilder} attaches {@code Utils.generateIcsFile}'s
   * output for an {@code ADDED} + {@code CONFIRMED} notification, where the
   * recipient's own {@code shouldAttachIcsFile} allows it), which an
   * all-day event does not survive unshifted: that writer takes no all-day
   * flag and never emits {@code VALUE=DATE}, so a day stored at UTC midnight
   * reaches a recipient west of it as the previous evening.
   * <p>
   * No creator only disables {@code isOtherAttendeeResponse}, so the responses
   * carried by the copied rows are stored as they stand. <b>They do not
   * survive the call</b>: {@code createEvent} broadcasts
   * {@code POST_CREATE_AGENDA_EVENT_EVENT}
   * a few lines further down, {@code AgendaReplyOnSaveListener} is registered
   * on it synchronously, and on an {@code ADDED} modification it answers
   * {@code NEEDS_ACTION} for every attendee who is not the modifier and
   * {@code ACCEPTED} for the one who is — the modifier's own copied answer no
   * more survives than anybody else's. That is the same end state an
   * occurrence whose payload names attendees already reaches, so the two doors
   * agree — but it is the listener that decides it, not these arguments. Only
   * a date the series does not give, or one of a series with several dates a
   * day that has no row yet, comes here (see below), and no test pins that end
   * state on it; the two arguments themselves have no observable
   * effect here either, so a change to the listener would change this
   * contract with the suite still green.
   * {@code resetResponses} is kept as
   * {@code status != CONFIRMED} to mirror the sibling; note the sibling reads
   * the <b>parent's</b> status, its event being a clone of it, while this path
   * reads the payload's, which {@code createEvent} has already defaulted to
   * {@code CONFIRMED}.
   * <p>
   * It applies to a payload shaped like an amendment of one date of a series —
   * {@link #isAmendmentOfADateOf} — so a payload merely naming a parent takes
   * nothing from anywhere, whether that parent is a non-repeating event or
   * another occurrence, whose recurrence {@code createEvent} nulls. That is
   * <b>not</b> the same set {@link #checkCanCreateEvent} relaxes the creation
   * right for, and deliberately so: the relaxation asks two further things —
   * the date must be one the series has, and it must not already be amended —
   * and this is a <b>superset</b> of it. One of the series' dates never comes
   * here, whatever calendar it is filed in and whether it has a row already:
   * {@link #writeDateOfSeries} saves it on its row, the series' copy at that
   * date when it has none, its answers kept. What still comes here and the
   * relaxation does not cover is a row a caller who <b>holds</b> the creation
   * right has legitimately created under an identifier the date check could
   * not resolve: an exceptional occurrence all the same, which owes its
   * attendees; withholding them would leave the orphan this method exists to
   * prevent. An ordinary event created with no attendee is a legitimate event
   * with no attendee and is left exactly as it was.
   *
   * @param occurrence the row just created, never null here
   * @param event the payload that created it, as the client sent it
   * @param parentEvent the stored event the payload names as parent, or null
   *          when it names none
   */
  private void inheritSeriesAttendees(Event occurrence, Event event, Event parentEvent) {
    if (occurrence == null) {
      return;
    }
    List<EventAttendee> inherited = cleanupAttendeeIds(inheritedSeriesAttendees(occurrence, event, parentEvent));
    if (inherited.isEmpty()) {
      return;
    }
    attendeeService.saveEventAttendees(occurrence,
                                       inherited,
                                       0,
                                       false,
                                       occurrence.getStatus() != EventStatus.CONFIRMED,
                                       null);
  }

  /**
   * @param date the date of a series being created, before or after it is
   *          stored: its occurrence id says which date
   * @param event the event the creation was asked with
   * @param parentEvent its series, null when it has none
   * @return the series&#39; attendees for that date, which a date created with
   *         no list of its own takes; empty when it takes none
   */
  private List<EventAttendee> inheritedSeriesAttendees(Event date, Event event, Event parentEvent) {
    if (parentEvent == null || !isAmendmentOfADateOf(event, parentEvent)) {
      return Collections.emptyList();
    }
    EventOccurrence eventOccurrence = date.getOccurrence();
    if (eventOccurrence == null || eventOccurrence.getId() == null) {
      return Collections.emptyList();
    }
    EventAttendeeList seriesAttendees = attendeeService.getEventAttendees(parentEvent.getId());
    if (seriesAttendees == null) {
      return Collections.emptyList();
    }
    return attendeesOfDate(seriesAttendees, eventOccurrence.getId());
  }

  /**
   * Anchors the dates of one occurrence on the dates of its series: the
   * occurrence keeps its own day, in the series&#39; zone when timed, and takes
   * the series&#39; time of day and duration, or keeps its own time on a series
   * with several dates a day. Shared by the creation of an exceptional
   * occurrence and by the propagation of a series change to the occurrences
   * that did not customise their dates, so both compute the same instant for
   * the same date.
   *
   * @param seriesEvent the recurrent parent, source of the time and duration
   * @param occurrenceEvent the occurrence whose dates are written
   * @param occurrenceId the date of the occurrence, already normalised
   */
  private void anchorOccurrenceDatesOnSeries(Event seriesEvent, Event occurrenceEvent, ZonedDateTime occurrenceId) {
    ZonedDateTime start = seriesEvent.getStart();
    ZonedDateTime end = seriesEvent.getEnd();
    long diffInSeconds = end.toEpochSecond() - start.toEpochSecond();

    ZonedDateTime occurrenceStart = null;
    if (seriesEvent.isAllDay()) {
      ZonedDateTime occurrenceStartTime = occurrenceId.withZoneSameLocal(seriesEvent.getTimeZoneId());
      occurrenceStart = start.withYear(occurrenceStartTime.getYear())
                             .withMonth(occurrenceStartTime.getMonthValue())
                             .withDayOfMonth(occurrenceStartTime.getDayOfMonth());
    } else {
      // Where an unmarked row of that identifier is read: the series' time of
      // day on the identifier's day in the series' zone, never on its UTC
      // day, which is another day where the series' local start falls on
      // another UTC day. At an hour the zone skips or repeats that day, the
      // date the rule gives instead, as the rule resolves it: read there
      // only, since expanding the rule walks it from its first date, and a
      // change of the series anchors every row it keeps
      Event ruleDate = isAtAnOffsetChange(seriesEvent, occurrenceId) ? dateOfRule(seriesEvent, occurrenceId) : null;
      occurrenceStart = (ruleDate == null ? dateReadUnmarked(seriesEvent, occurrenceId) : ruleDate).getStart();
    }
    occurrenceEvent.setStart(occurrenceStart);
    occurrenceEvent.setEnd(occurrenceStart.plusSeconds(diffInSeconds));
    adjustEventDatesForWrite(occurrenceEvent);
  }

  /**
   * Whether the series' time of day falls, on the day of an identifier in the
   * series' zone, in an hour that zone skips or repeats, where the instant of
   * that time is the rule's to resolve. Never on a series with several dates
   * a day, whose identifier is the instant of its date.
   *
   * @param series the timed series
   * @param occurrenceId the date's identifier, normalised on the series
   * @return whether the zone's offset changes at that time of that day
   */
  private boolean isAtAnOffsetChange(Event series, ZonedDateTime occurrenceId) {
    if (Utils.hasSeveralDatesADay(series.getRecurrence())) {
      return false;
    }
    ZoneId zone = series.getTimeZoneId() == null ? ZoneOffset.UTC : series.getTimeZoneId();
    LocalDateTime time = Utils.getSeriesDate(series, occurrenceId)
                              .atTime(series.getStart().withZoneSameInstant(zone).toLocalTime());
    return zone.getRules().getTransition(time) != null;
  }

  /**
   * Applies a change made on a whole series to the dates of that series which
   * were individually modified, instead of deleting them.
   * <p>
   * <strong>The loop visits every stored exceptional occurrence of the
   * series</strong>, not only the ones a user customised: the reminder
   * computing job and its listener materialise a row for every occurrence of
   * every confirmed recurrent event in the next two days, so the existence of a
   * row carries no user intent. Telling the two apart is precisely what the
   * merge below does, property by property.
   * <p>
   * The rule is per property, not per occurrence: a change on the series
   * reaches a customised date like any other, <strong>except</strong> on the
   * properties customised there, which keep their value. Deleting those rows
   * on every save would instead discard, when the summary of a weekly meeting
   * is corrected, the room changed on one date, the date cancelled on another,
   * and the answers attached to both.
   * <p>
   * Which properties were customised is recorded nowhere: an exceptional
   * occurrence is a full clone of its series and the only marker it carries is
   * the one for its dates. So it is derived, by comparing three terms the way a
   * merge does: a property of the occurrence that still equals the series value
   * <em>before</em> the change was inherited and follows the change; one that
   * differs was customised and is kept. The single blind spot is a property a
   * user deliberately re-typed to the series value, which is indistinguishable
   * from an inherited one and follows the change.
   * <p>
   * A row that carries no intent at all — every merged property equal to the
   * series as it was, dates not moved, attendees, conferences and reminders
   * the ones the series gave it for that date — is the reminder job's materialisation of an
   * upcoming date: it is dropped rather than merged, and the job rebuilds it
   * from the new series when the date comes near. The loop therefore works on
   * the rows a user touched, not on every date the job ever materialised. An
   * occurrence whose date the new recurrence no longer produces is the other
   * case where the row is deleted.
   *
   * @param storedSeries the series as it was before this save
   * @param updatedSeries the series as it is being saved
   * @param previousSeriesAttendees the attendee list of the series as it was
   *          before this save, or null on a path that cannot change it (a field
   *          patch) — the deltas are then empty and no membership travels
   * @param previousSeriesConferences the conferences of the series as they were
   *          before this save, or null on a path that cannot change them
   * @param modifierIdentityId who is saving, recorded on every row this touches
   */
  private void applySeriesChangeToExceptionalOccurrences(Event storedSeries,
                                                         Event updatedSeries,
                                                         List<EventAttendee> previousSeriesAttendees,
                                                         List<EventConference> previousSeriesConferences,
                                                         long modifierIdentityId) {
    long seriesId = updatedSeries.getId();
    List<Event> occurrences = readExceptionalOccurrences(seriesId);
    if (occurrences.isEmpty()) {
      return;
    }
    // The series as the rows were cloned from it: a row equal to it carries
    // inheritance, not intent. A path that cannot change a list passes null,
    // and the current list is then that reference.
    List<EventAttendee> seriesAttendeesBefore = previousSeriesAttendees != null ? previousSeriesAttendees
                                                                               : attendeeService.getEventAttendees(seriesId)
                                                                                                .getEventAttendees();
    List<EventConference> seriesConferencesBefore = previousSeriesConferences != null ? previousSeriesConferences
                                                                                     : conferenceService.getEventConferences(seriesId);
    // Reminders are read as they are now: a per-user save on the series has
    // just been carried onto its rows, so a row nobody touched equals it
    List<EventReminder> seriesReminders = reminderService.getEventReminders(seriesId);
    List<EventConference> seriesConferencesAfter = conferenceService.getEventConferences(seriesId);
    boolean conferencesChanged = !conferenceKeys(seriesConferencesBefore).equals(conferenceKeys(seriesConferencesAfter));
    OccurrenceLists seriesBefore = new OccurrenceLists(seriesAttendeesBefore, seriesConferencesBefore, seriesReminders);
    // Who the series gained and lost, computed once: a date individually
    // modified is not a place to hide from an invitation or from its
    // withdrawal
    Set<Long> attendeesAddedToSeries = new HashSet<>();
    Set<Long> attendeesRemovedFromSeries = new HashSet<>();
    if (previousSeriesAttendees != null) {
      Set<Long> before = attendeeIdentityIds(previousSeriesAttendees);
      Set<Long> after = attendeeIdentityIds(attendeeService.getEventAttendees(updatedSeries.getId()).getEventAttendees());
      attendeesAddedToSeries.addAll(after);
      attendeesAddedToSeries.removeAll(before);
      attendeesRemovedFromSeries.addAll(before);
      attendeesRemovedFromSeries.removeAll(after);
    }
    // Expanding a recurrence costs more than everything else in this loop, and
    // only a change of the rule or of the times can make a date disappear from
    // it: a corrected summary cannot, so it does not pay for the expansion
    boolean datesOrRuleChanged = datesOrRuleChanged(storedSeries, updatedSeries);
    // Read once: every occurrence lives in the calendar of its series, and the
    // open invariant is evaluated against it for each of them below
    Calendar seriesCalendar = agendaCalendarService.getCalendarById(updatedSeries.getCalendarId());
    // A date over keeps its limit and its answers: a change of the series
    // decides nothing there
    SeriesDates seriesDates = new SeriesDates(storedSeries, () -> occurrences, ZonedDateTime.now(ZoneOffset.UTC));
    // Read before the first of them takes the identifier of another date
    List<ZonedDateTime> storedIds = occurrences.stream()
                                               .map(Event::getOccurrence)
                                               .filter(stored -> stored != null && stored.getId() != null)
                                               .map(EventOccurrence::getId)
                                               .toList();
    for (Event occurrence : occurrences) {
      long occurrenceEventId = occurrence.getId();
      if (occurrence.getOccurrence() == null || occurrence.getOccurrence().getId() == null) {
        continue;
      }
      Event occurrenceBeforeMerge = occurrence.clone();
      ZonedDateTime occurrenceId = occurrence.getOccurrence().getId();
      ZonedDateTime keptId = datesOrRuleChanged ? getDateStillProduced(storedSeries, updatedSeries, occurrenceId, storedIds)
                                                : occurrenceId;
      if (keptId == null) {
        // The one case where a date individually modified is dropped, and it
        // takes its attendees, their answers, its conferences and its reminders
        // with it: said here rather than left silent
        LOG.info("Event {}: the recurrence no longer produces {}, dropping the exceptional occurrence {} saved for that date",
                 updatedSeries.getId(),
                 occurrenceId,
                 occurrenceEventId);
        agendaEventStorage.deleteEventAfterRead(occurrenceEventId);
        continue;
      }
      // Read once per row: they decide whether the row carries intent, and the
      // conference merge below reuses them
      OccurrenceLists rowLists = new OccurrenceLists(attendeeService.getEventAttendees(occurrenceEventId).getEventAttendees(),
                                                     conferenceService.getEventConferences(occurrenceEventId),
                                                     reminderService.getEventReminders(occurrenceEventId));
      if (!carriesUserIntent(occurrence, storedSeries, occurrenceId, rowLists, seriesBefore)) {
        LOG.debug("Event {}: the exceptional occurrence {} saved for {} carries nothing of its own, dropping it; the reminder job rebuilds it from the series",
                  seriesId,
                  occurrenceEventId,
                  occurrenceId);
        agendaEventStorage.deleteEventAfterRead(occurrenceEventId);
        continue;
      }
      // Structural, never a customisation: an occurrence lives in the calendar
      // of its series, under an identifier by which the list takes its day out
      // of the series
      occurrence.setCalendarId(updatedSeries.getCalendarId());
      occurrence.getOccurrence().setId(keptId);
      occurrence.setSummary(mergeOccurrenceProperty(occurrence.getSummary(),
                                                    storedSeries.getSummary(),
                                                    updatedSeries.getSummary()));
      occurrence.setDescription(mergeOccurrenceProperty(occurrence.getDescription(),
                                                        storedSeries.getDescription(),
                                                        updatedSeries.getDescription()));
      occurrence.setLocation(mergeOccurrenceProperty(occurrence.getLocation(),
                                                     storedSeries.getLocation(),
                                                     updatedSeries.getLocation()));
      occurrence.setColor(mergeOccurrenceProperty(occurrence.getColor(), storedSeries.getColor(), updatedSeries.getColor()));
      occurrence.setAvailability(mergeOccurrenceProperty(occurrence.getAvailability(),
                                                         storedSeries.getAvailability(),
                                                         updatedSeries.getAvailability()));
      // A property the merge does not name is one a series change never
      // reaches on a customised date, and this one decides what a published
      // calendar link shows of the event, so a date left more visible than its
      // series leaks.
      // Compared once a null is read as DEFAULT — the meaning the column already
      // has everywhere visibility is honoured ("a null reads as not masked").
      // VISIBILITY is nullable by design, and a database whose addColumn does
      // not backfill leaves every pre-1.0.0-44 row null; the first full save of
      // such a date writes DEFAULT onto its row while its series stays null,
      // and a plain equality would then read that date as customised and leave
      // it published when the series is made private.
      occurrence.setVisibility(mergeOccurrenceProperty(visibilityOf(occurrence),
                                                       visibilityOf(storedSeries),
                                                       visibilityOf(updatedSeries)));
      occurrence.setTimeZoneId(mergeOccurrenceProperty(occurrence.getTimeZoneId(),
                                                       storedSeries.getTimeZoneId(),
                                                       updatedSeries.getTimeZoneId()));
      occurrence.setAllDay(mergeOccurrenceProperty(occurrence.isAllDay(),
                                                   storedSeries.isAllDay(),
                                                   updatedSeries.isAllDay()));
      mergeOpenRuleProperties(occurrence, storedSeries, updatedSeries);
      // Judged on the date it had, as the checks made before the save judge it
      boolean over = seriesDates.isOver(occurrenceBeforeMerge);
      mergeOpenAndCapacity(occurrence, storedSeries, updatedSeries, seriesCalendar, over, attendeesRemovedFromSeries);
      keepLimitAboveAccepted(occurrenceBeforeMerge, occurrence, attendeesRemovedFromSeries, updatedSeries.getId());
      if (closes(occurrenceBeforeMerge, occurrence)) {
        // Said here: a move of dates under another series closes them with no
        // confirmation asked (K8)
        LOG.info("Event {}: the exceptional occurrence {} saved for {} is closed by the change, its limit removed",
                 updatedSeries.getId(),
                 occurrenceEventId,
                 occurrenceId);
      }
      // The dates have the one explicit marker the model carries, so they need
      // no comparison: an occurrence that was moved keeps its own dates, one
      // that was not follows the series' time and duration on its own day
      if (!occurrence.getOccurrence().isDatesModified()) {
        anchorOccurrenceDatesOnSeries(updatedSeries, occurrence, keptId);
      }
      boolean datesMoved = !isSameInstant(occurrenceBeforeMerge.getStart(), occurrence.getStart());
      Event storedOccurrence = occurrence;
      if (!occurrence.equals(occurrenceBeforeMerge)) {
        occurrence.setModifierId(updatedSeries.getModifierId());
        occurrence.setUpdated(ZonedDateTime.now());
        storedOccurrence = agendaEventStorage.updateEvent(occurrence);
      }

      if (datesMoved) {
        // The trigger date of a reminder is stored, not recomputed when it is
        // due, so moving the date of an occurrence leaves every reminder of
        // every attendee pointing at the old time. Recomputed here for all
        // receivers: the variant that follows occurrences elsewhere works on
        // the acting user alone.
        if (!rowLists.reminders().isEmpty()) {
          reminderService.saveEventReminders(storedOccurrence, rowLists.reminders());
        }
      }

      // Conferences merge like the properties: a row whose links are the ones
      // the series had takes the series' new ones, a row with links of its own
      // keeps them. Without it a changed meeting link never reaches the dates
      // the reminder job materialised for the next days.
      if (conferencesChanged && hasSeriesConferences(rowLists.conferences(), seriesConferencesBefore)) {
        conferenceService.saveEventConferences(storedOccurrence.getId(),
                                               copyConferencesTo(seriesConferencesAfter, storedOccurrence.getId()));
      }

      List<EventAttendee> dateAttendees = rowLists.attendees();
      if (!isSameInstant(occurrenceId, keptId)) {
        // Not part of the attendee service's contract, as the promotion
        dateAttendees = ((AgendaEventAttendeeServiceImpl) attendeeService).keepAttendeesOfDate(occurrenceEventId,
                                                                                               dateAttendees,
                                                                                               occurrenceId);
      }
      applySeriesMembershipChange(storedOccurrence,
                                  dateAttendees,
                                  attendeesAddedToSeries,
                                  attendeesRemovedFromSeries,
                                  modifierIdentityId,
                                  over);
      if (!over) {
        applyCapacityChange(occurrenceBeforeMerge, storedOccurrence);
      }
    }
  }

  /**
   * Merges the open flag and the limit of a date individually modified like
   * its other properties, then clamps both. The flag is the one
   * canRespondToEvent reads, so a value customised on one date must not
   * survive a change to the series that has to lock it — a series turned into
   * a date poll, moved to a personal calendar, or whose participants may now
   * modify it or invite — and a date that cannot be open holds no limit: a
   * series change closing it removes it, its waiting list then confirmed
   * (D15). A date whose limit is its own keeps it (D16), and so does a date
   * over. The status and the two permissions read are the ones already
   * merged, the calendar the series' own.
   *
   * @param occurrence the date's row, its other properties merged
   * @param storedSeries the series before the change
   * @param updatedSeries the series after the change
   * @param seriesCalendar the series' calendar
   * @param over whether the date is over
   * @param removedFromSeries the identities the change removes from the
   *          series, which leave the date with it (applySeriesMembershipChange)
   */
  private void mergeOpenAndCapacity(Event occurrence,
                                    Event storedSeries,
                                    Event updatedSeries,
                                    Calendar seriesCalendar,
                                    boolean over,
                                    Set<Long> removedFromSeries) {
    occurrence.setOpen(openAfterMerge(occurrence, storedSeries, updatedSeries, seriesCalendar, removedFromSeries));
    int capacity = over ? SeatRule.capacityOf(occurrence)
                        : mergeOccurrenceProperty(SeatRule.capacityOf(occurrence),
                                                  SeatRule.capacityOf(storedSeries),
                                                  SeatRule.capacityOf(updatedSeries));
    occurrence.setCapacity(canHaveCapacity(occurrence, seriesCalendar) ? capacity : 0);
  }

  /**
   * Merges into a date individually modified the properties of a series
   * change that canBeOpen reads: its status and the two participant
   * permissions.
   *
   * @param occurrence the date's row
   * @param storedSeries the series before the change
   * @param updatedSeries the series after the change
   */
  private void mergeOpenRuleProperties(Event occurrence, Event storedSeries, Event updatedSeries) {
    occurrence.setStatus(mergeOccurrenceProperty(occurrence.getStatus(), storedSeries.getStatus(), updatedSeries.getStatus()));
    occurrence.setAllowAttendeeToUpdate(mergeOccurrenceProperty(occurrence.isAllowAttendeeToUpdate(),
                                                                storedSeries.isAllowAttendeeToUpdate(),
                                                                updatedSeries.isAllowAttendeeToUpdate()));
    occurrence.setAllowAttendeeToInvite(mergeOccurrenceProperty(occurrence.isAllowAttendeeToInvite(),
                                                                storedSeries.isAllowAttendeeToInvite(),
                                                                updatedSeries.isAllowAttendeeToInvite()));
  }

  /**
   * Whether a date individually modified is open once a series change is
   * merged into it, before the people the series gains reach it: the merged
   * flag, the open invariant holding.
   *
   * @param occurrence the date's row, its flag not merged yet, its status and
   *          participant permissions merged (mergeOpenRuleProperties)
   * @param storedSeries the series before the change
   * @param updatedSeries the series after the change
   * @param seriesCalendar the series' calendar
   * @param removedFromSeries the identities the change removes from the
   *          series, which leave the date with it (applySeriesMembershipChange)
   * @return whether the merge leaves the date open
   */
  private boolean openAfterMerge(Event occurrence,
                                 Event storedSeries,
                                 Event updatedSeries,
                                 Calendar seriesCalendar,
                                 Set<Long> removedFromSeries) {
    boolean open = Boolean.TRUE.equals(mergeOccurrenceProperty(occurrence.getOpen(),
                                                               storedSeries.getOpen(),
                                                               updatedSeries.getOpen()))
        && canBeOpen(occurrence, seriesCalendar);
    // A date holding a person from outside the platform is not opened with its
    // series: it stays closed, as when the invariant fails. One already open
    // is not closed here, which would be a closing path of its own. The list
    // read is the one the change leaves the date with: a guest the series
    // removes in the same change leaves the date too
    return open && (Boolean.TRUE.equals(occurrence.getOpen())
        || !Utils.holdsExternalGuest(identityManager,
                                     attendeeService.getEventAttendees(occurrence.getId())
                                                    .getEventAttendees()
                                                    .stream()
                                                    .filter(attendee -> !removedFromSeries.contains(attendee.getIdentityId()))
                                                    .toList()));
  }

  /**
   * Keeps the limit of a date individually modified when a change of its
   * series would lower it below the Yes answers the date holds, the attendees
   * the change removes not counted. A save of the series refuses such a limit
   * before writing anything, so only the move of dates under another series
   * reaches it: its dialog chains it between two other writes, where a refusal
   * would leave two series overlapping. Logged.
   *
   * @param before the date's row before the merge
   * @param merged the date's row, its limit merged
   * @param removedIdentityIds the attendees the change removes from the series
   * @param seriesId the series the date is merged into
   */
  private void keepLimitAboveAccepted(Event before, Event merged, Set<Long> removedIdentityIds, long seriesId) {
    int capacityBefore = SeatRule.capacityOf(before);
    int capacity = SeatRule.capacityOf(merged);
    if (!tightens(capacityBefore, capacity)) {
      return;
    }
    int accepted = SeatRule.acceptedAt(keptRows(before.getId(), EventAttendeeResponse.ACCEPTED, removedIdentityIds), null, 0);
    if (accepted > capacity) {
      merged.setCapacity(capacityBefore);
      LOG.info("Event {}: the exceptional occurrence {} keeps its own limit ({}, 0 for none), the limit {} being below its {} accepted participants",
               seriesId,
               before.getId(),
               capacityBefore,
               capacity,
               accepted);
    }
  }

  /**
   * Carries the people the series gained and lost into one date individually
   * modified, leaving the people invited on that date alone untouched — the
   * same rule as the properties, applied to a set.
   *
   * @param occurrence the stored occurrence, as it is after the properties were
   *          merged
   * @param occurrenceAttendees its attendees, as read before the merge
   * @param addedToSeries identities the series gained
   * @param removedFromSeries identities the series lost
   * @param modifierIdentityId who is saving
   * @param over whether the date is over: it keeps its answers, the seat a
   *          removal frees there going to nobody
   */
  private void applySeriesMembershipChange(Event occurrence,
                                           List<EventAttendee> occurrenceAttendees,
                                           Set<Long> addedToSeries,
                                           Set<Long> removedFromSeries,
                                           long modifierIdentityId,
                                           boolean over) {
    if (addedToSeries.isEmpty() && removedFromSeries.isEmpty()) {
      return;
    }
    List<EventAttendee> merged = occurrenceAttendees.stream()
                                                    .filter(attendee -> !removedFromSeries.contains(attendee.getIdentityId()))
                                                    .collect(Collectors.toList());
    Set<Long> present = attendeeIdentityIds(merged);
    for (Long identityId : addedToSeries) {
      if (!present.contains(identityId)) {
        merged.add(new EventAttendee(0, occurrence.getId(), identityId, null));
      }
    }
    Set<Long> attendeesBefore = attendeeIdentityIds(occurrenceAttendees);
    if (attendeeIdentityIds(merged).equals(attendeesBefore)) {
      return;
    }
    if (over) {
      // Not part of the attendee service's contract, as the promotion
      ((AgendaEventAttendeeServiceImpl) attendeeService).saveOverDateAttendees(occurrence, merged, modifierIdentityId);
    } else {
      attendeeService.saveEventAttendees(occurrence,
                                         merged,
                                         modifierIdentityId,
                                         false,
                                         false,
                                         new AgendaEventModification(occurrence.getId(),
                                                                     occurrence.getCalendarId(),
                                                                     modifierIdentityId));
    }
    // Removing the attendee row does not remove the reminders that person set
    // on that date: nothing listens to the attendee-deleted event, and a
    // reminder is sent from its own stored trigger date with no attendance
    // check, so they are removed here.
    for (Long identityId : removedFromSeries) {
      if (attendeesBefore.contains(identityId)) {
        reminderService.removeUserReminders(occurrence.getId(), identityId);
      }
    }
  }

  /**
   * Whether an exceptional occurrence row holds anything a user put there, read
   * against the series as it was when the row was cloned from it: a property
   * that differs, dates that were moved, or an attendee list, a conference list
   * or a reminder list other than the series' own for that date. A row with
   * none of these is the reminder job's materialisation of an
   * upcoming date, which the job rebuilds from the series whenever it needs it.
   *
   * @param row the stored occurrence, before the merge
   * @param storedSeries the series before the change
   * @param occurrenceId the date the row stands for
   * @param rowLists the row's attendees, conferences and reminders
   * @param seriesLists the series' attendees, conferences and reminders before
   *          the change
   * @return whether the row is kept and merged rather than dropped
   */
  private boolean carriesUserIntent(Event row,
                                    Event storedSeries,
                                    ZonedDateTime occurrenceId,
                                    OccurrenceLists rowLists,
                                    OccurrenceLists seriesLists) {
    if (row.getOccurrence().isDatesModified()
        || !Objects.equals(row.getSummary(), storedSeries.getSummary())
        || !Objects.equals(row.getDescription(), storedSeries.getDescription())
        || !Objects.equals(row.getLocation(), storedSeries.getLocation())
        || !Objects.equals(row.getColor(), storedSeries.getColor())
        || row.getAvailability() != storedSeries.getAvailability()
        || visibilityOf(row) != visibilityOf(storedSeries)
        || row.getStatus() != storedSeries.getStatus()
        || !Objects.equals(row.getTimeZoneId(), storedSeries.getTimeZoneId())
        || row.isAllDay() != storedSeries.isAllDay()
        || row.isAllowAttendeeToUpdate() != storedSeries.isAllowAttendeeToUpdate()
        || row.isAllowAttendeeToInvite() != storedSeries.isAllowAttendeeToInvite()
        || Boolean.TRUE.equals(row.getOpen()) != Boolean.TRUE.equals(storedSeries.getOpen())
        || SeatRule.capacityOf(row) != SeatRule.capacityOf(storedSeries)) {
      return true;
    }
    // Compared with the series' attendee rows valid at that date, the ones the
    // row was built with
    List<EventAttendee> seriesAttendeesOnThatDate = attendeesOfDate(new EventAttendeeList(seriesLists.attendees()), occurrenceId);
    // Reminders are compared with the series' reminders that apply to that
    // date, the ones the row was built with: one turned off on the date alone
    // is intent, and so is one set there, even when the series carries the
    // same reminder for another range of its dates
    List<EventReminder> seriesRemindersOnThatDate = remindersOnThatDate(seriesLists.reminders(), occurrenceId);
    return !attendeeResponses(rowLists.attendees()).equals(attendeeResponses(seriesAttendeesOnThatDate))
        || !hasSeriesConferences(rowLists.conferences(), seriesLists.conferences())
        || !reminderKeys(rowLists.reminders()).equals(reminderKeys(seriesRemindersOnThatDate));
  }

  /**
   * @param reminders the series' reminders
   * @param occurrenceId a date of the series
   * @return the ones that apply to that date by the range each carries, the
   *         filter the row was built with
   */
  private List<EventReminder> remindersOnThatDate(List<EventReminder> reminders, ZonedDateTime occurrenceId) {
    if (reminders == null) {
      return Collections.emptyList();
    }
    return reminders.stream()
                    .filter(reminder -> (reminder.getFromOccurrenceId() == null
                        || reminder.getFromOccurrenceId().isEqual(occurrenceId)
                        || reminder.getFromOccurrenceId().isBefore(occurrenceId))
                        && (reminder.getUntilOccurrenceId() == null || reminder.getUntilOccurrenceId().isAfter(occurrenceId)))
                    .toList();
  }

  /**
   * @param attendees an attendee list
   * @return each identity's answer, an unanswered invitation read as
   *         {@link EventAttendeeResponse#NEEDS_ACTION}
   */
  private Map<Long, EventAttendeeResponse> attendeeResponses(List<EventAttendee> attendees) {
    Map<Long, EventAttendeeResponse> responses = new HashMap<>();
    if (attendees != null) {
      for (EventAttendee attendee : attendees) {
        responses.put(attendee.getIdentityId(),
                      attendee.getResponse() == null ? EventAttendeeResponse.NEEDS_ACTION : attendee.getResponse());
      }
    }
    return responses;
  }

  /**
   * @param conferences a conference list
   * @return what each conference is, without the row ids that differ between
   *         a series and the rows cloned from it
   */
  private Set<String> conferenceKeys(List<EventConference> conferences) {
    Set<String> keys = new HashSet<>();
    if (conferences != null) {
      for (EventConference conference : conferences) {
        keys.add(String.join("|",
                             String.valueOf(conference.getType()),
                             String.valueOf(conference.getUrl()),
                             String.valueOf(conference.getPhone()),
                             String.valueOf(conference.getAccessCode()),
                             String.valueOf(conference.getDescription())));
      }
    }
    return keys;
  }

  /**
   * @param rowConferences the conferences of a date of the series
   * @param seriesConferences the series' conferences
   * @return whether the date holds the series' conferences
   */
  private boolean hasSeriesConferences(List<EventConference> rowConferences, List<EventConference> seriesConferences) {
    return conferenceKeys(rowConferences).equals(conferenceKeys(seriesConferences));
  }

  /**
   * @param reminders a reminder list
   * @return who is reminded how long before, without the row ids and the
   *         trigger dates that differ between a series and its dates
   */
  private Set<String> reminderKeys(List<EventReminder> reminders) {
    Set<String> keys = new HashSet<>();
    if (reminders != null) {
      for (EventReminder reminder : reminders) {
        keys.add(reminder.getReceiverId() + "|" + reminder.getBefore() + "|" + reminder.getBeforePeriodType());
      }
    }
    return keys;
  }

  /**
   * @param conferences the conferences to copy
   * @param eventId the row they are copied onto
   * @return copies with no id of their own yet, attached to that row
   */
  private List<EventConference> copyConferencesTo(List<EventConference> conferences, long eventId) {
    List<EventConference> copies = new ArrayList<>();
    for (EventConference conference : conferences) {
      EventConference copy = conference.clone();
      copy.setId(0);
      copy.setEventId(eventId);
      copies.add(copy);
    }
    return copies;
  }

  /**
   * Whether two recurrences describe the same dates, compared on the rule both
   * carry once they have been read back from storage.
   *
   * @param storedSeries the series before the change
   * @param updatedSeries the series after it
   * @return whether the rule is unchanged
   */
  private boolean sameRecurrenceRule(Event storedSeries, Event updatedSeries) {
    EventRecurrence before = storedSeries.getRecurrence();
    EventRecurrence after = updatedSeries.getRecurrence();
    if (before == null || after == null) {
      return before == after;
    }
    return StringUtils.equals(before.getRrule(), after.getRrule());
  }

  /**
   * @param first a moment, or null
   * @param second another moment, or null
   * @return whether both name the same instant, two nulls included
   */
  private boolean isSameInstant(ZonedDateTime first, ZonedDateTime second) {
    if (first == null || second == null) {
      return first == null && second == null;
    }
    return first.toInstant().equals(second.toInstant());
  }

  /**
   * @param attendees an attendee list
   * @return the identities it names, without duplicates
   */
  private Set<Long> attendeeIdentityIds(List<EventAttendee> attendees) {
    return attendees == null ? new HashSet<>()
                             : attendees.stream().map(EventAttendee::getIdentityId).collect(Collectors.toSet());
  }

  /**
   * One property of one occurrence, merged against the series change.
   *
   * @param occurrenceValue the value the occurrence carries today
   * @param storedSeriesValue the value the series carried before the change
   * @param updatedSeriesValue the value the series carries after it
   * @return the new series value when the occurrence had inherited the old one,
   *         the occurrence&#39;s own value when it had been customised
   */
  private <T> T mergeOccurrenceProperty(T occurrenceValue, T storedSeriesValue, T updatedSeriesValue) {
    return Objects.equals(occurrenceValue, storedSeriesValue) ? updatedSeriesValue : occurrenceValue;
  }

  /**
   * @param event an event as stored
   * @return its visibility, a legacy null read as
   *         {@link EventVisibility#DEFAULT} — the value the publish boundary
   *         already gives it
   */
  private EventVisibility visibilityOf(Event event) {
    return event.getVisibility() == null ? EventVisibility.DEFAULT : event.getVisibility();
  }

  /**
   * Whether a series change can make a date disappear from the recurrence:
   * only a change of the rule or of the times can.
   *
   * @param storedSeries the series before the change
   * @param updatedSeries the series after the change
   * @return whether the dates the change keeps are to be checked against the
   *         new recurrence (getDateStillProduced)
   */
  private boolean datesOrRuleChanged(Event storedSeries, Event updatedSeries) {
    return !sameRecurrenceRule(storedSeries, updatedSeries)
        || !isSameInstant(storedSeries.getStart(), updatedSeries.getStart())
        || !isSameInstant(storedSeries.getEnd(), updatedSeries.getEnd());
  }

  /**
   * The date of a stored occurrence in the recurrence of the series as it is
   * being saved. Deleting a row is the consequence of finding none. A row is
   * the exception of the date of its day in the series' zone, where the days
   * can be compared ({@link #areDaysComparable}). The list
   * ({@link #isSameOccurrenceDate}) may not recognise that date, or may take
   * another one for it, too, and the row then takes the identifier of that
   * date. A row whose day has no date is left to the rule of the list, which
   * would keep it on its former day: it follows to the new day instead, when
   * that day is free ({@link #getDateFollowed}). A row the rule of the list
   * finds a date for is never lost.
   *
   * @param storedSeries the series before the change
   * @param series the series as it is being saved
   * @param occurrenceId the date of the stored occurrence
   * @param storedIds the dates of all the stored occurrences, before the
   *          change; not needed to know only whether the date is lost
   * @return the identifier the row keeps or takes; null when the new recurrence
   *         no longer produces that date
   */
  private ZonedDateTime getDateStillProduced(Event storedSeries,
                                             Event series,
                                             ZonedDateTime occurrenceId,
                                             List<ZonedDateTime> storedIds) {
    if (series.getRecurrence() == null) {
      return null;
    }
    LocalDate occurrenceDate = occurrenceId.withZoneSameInstant(ZoneOffset.UTC).toLocalDate();
    // No limit: the three-day window bounds the expansion per frequency, not
    // absolutely — three dates for a daily rule, 72 for an hourly one — and a
    // cap sized for the first would silently answer no for the second, whose
    // dates all fall on the first day. Finding none deletes a row, so the cap
    // is the more expensive mistake of the two
    List<Event> occurrences = Utils.getOccurrences(series, occurrenceDate.minusDays(1), occurrenceDate.plusDays(1), 0);
    if (occurrences == null) {
      return null;
    }
    List<ZonedDateTime> computedIds = occurrences.stream()
                                                 .map(Event::getOccurrence)
                                                 .filter(computed -> computed != null && computed.getId() != null)
                                                 .map(EventOccurrence::getId)
                                                 .toList();
    List<ZonedDateTime> listedWith = computedIds.stream().filter(id -> isSameOccurrenceDate(id, occurrenceId)).toList();
    if (areDaysComparable(storedSeries, series)) {
      ZonedDateTime dateOfDay = computedIds.stream()
                                           .filter(id -> Utils.isSameSeriesDate(series, id, occurrenceId))
                                           .findFirst()
                                           .orElse(null);
      if (dateOfDay != null) {
        return listedWith.equals(List.of(dateOfDay)) ? occurrenceId : dateOfDay;
      }
      if (!listedWith.isEmpty()) {
        return getDateFollowed(storedSeries, series, occurrenceId, listedWith, storedIds);
      }
    }
    return listedWith.isEmpty() ? null : occurrenceId;
  }

  /**
   * The new date a stored occurrence follows its series to, when the series
   * moves to another day and no longer has the occurrence's own: from Monday
   * evening to Tuesday morning, a Monday changed or cancelled on its own becomes
   * that Tuesday. Never a day the series already had, whose own occurrence
   * keeps it, nor a date another stored occurrence stands for, one an earlier
   * change left on a former day for example. The occurrence then stays on its
   * former day, where the list shows it in place of the new date.
   *
   * @param storedSeries the series before the change
   * @param series the series as it is being saved
   * @param occurrenceId the date of the stored occurrence
   * @param newDates the dates of the changed series the list takes for it: one
   *          at most is on a free day, since its own day has none
   * @param storedIds the dates of all the stored occurrences, before the change
   * @return the identifier of the new date, the occurrence's own when none is
   *         free
   */
  private ZonedDateTime getDateFollowed(Event storedSeries,
                                        Event series,
                                        ZonedDateTime occurrenceId,
                                        List<ZonedDateTime> newDates,
                                        List<ZonedDateTime> storedIds) {
    return newDates.stream()
                   .filter(newDate -> !hasDateOnDayOf(storedSeries, newDate))
                   .filter(newDate -> storedIds.stream()
                                               .filter(storedId -> !isSameInstant(storedId, occurrenceId))
                                               .noneMatch(storedId -> isSameOccurrenceDate(newDate, storedId)
                                                   || Utils.isSameSeriesDate(series, newDate, storedId)))
                   .findFirst()
                   .orElse(occurrenceId);
  }

  /**
   * @param series a timed series with one date a day at most
   * @param date a moment
   * @return whether the series has a date on the day of that moment, in its zone
   */
  private boolean hasDateOnDayOf(Event series, ZonedDateTime date) {
    if (series.getRecurrence() == null) {
      return Utils.isSameSeriesDate(series, series.getStart(), date);
    }
    LocalDate day = date.withZoneSameInstant(ZoneOffset.UTC).toLocalDate();
    return Utils.getOccurrences(series, day.minusDays(1), day.plusDays(1), 0)
                .stream()
                .anyMatch(computed -> Utils.isSameSeriesDate(series, computed.getOccurrence().getId(), date));
  }

  /**
   * Whether the dates of a series, before and after a change, are told apart by
   * their day in its zone. Not where a stored date would be read on another day
   * than it was written for: a change of zone, whole days, or several dates a
   * day. Nor for a split and a move of dates, where the other series begins on
   * another day without its dates moving.
   *
   * @param storedSeries the series before the change
   * @param series the series as it is being saved
   * @return true when a stored date is the one of its day
   */
  private boolean areDaysComparable(Event storedSeries, Event series) {
    return storedSeries.getId() == series.getId()
        && !storedSeries.isAllDay()
        && !series.isAllDay()
        && Objects.equals(storedSeries.getTimeZoneId(), series.getTimeZoneId())
        && !Utils.hasSeveralDatesADay(storedSeries.getRecurrence())
        && !Utils.hasSeveralDatesADay(series.getRecurrence());
  }

  /**
   * Whether a date produced by a recurrence and the date stored on an
   * exceptional occurrence designate the same occurrence. The UTC day, plus the
   * twelve-hour tolerance kept for identifiers produced before TASK-39591: the
   * formula changed for all-day events only, and an all-day row of a zone east
   * of UTC then sits on the previous UTC day, less than twelve hours away.
   *
   * @param computedOccurrenceId the date the recurrence produces
   * @param storedOccurrenceId the date stored on the occurrence row
   * @return whether both designate the same occurrence
   */
  private boolean isSameOccurrenceDate(ZonedDateTime computedOccurrenceId, ZonedDateTime storedOccurrenceId) {
    return computedOccurrenceId.withZoneSameInstant(ZoneOffset.UTC)
                               .toLocalDate()
                               .isEqual(storedOccurrenceId.withZoneSameInstant(ZoneOffset.UTC).toLocalDate())
        || Math.abs(storedOccurrenceId.toEpochSecond() - computedOccurrenceId.toEpochSecond()) < 43200;
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public List<Long> moveExceptionalOccurrences(long fromEventId,
                                               long toEventId,
                                               ZonedDateTime fromDate,
                                               long userIdentityId) throws IllegalAccessException, AgendaException {
    if (fromDate == null) {
      throw new IllegalArgumentException(SERIES_SPLIT_NOT_ALLOWED);
    }
    Event fromSeries = agendaEventStorage.getEventById(fromEventId);
    Event toSeries = agendaEventStorage.getEventById(toEventId);
    if (fromSeries == null || toSeries == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
    }
    // Both series are written, so the right asked is the one each of their
    // saves asks: a split grants nothing a save would not
    if (!canUpdateEvent(fromSeries, userIdentityId) || !canUpdateEvent(toSeries, userIdentityId)) {
      throw new IllegalAccessException("User " + userIdentityId + " is not allowed to move the exceptional occurrences of event "
          + fromEventId + " under event " + toEventId);
    }
    checkSeriesSplit(fromSeries, toSeries);
    // Both series are locked, in ascending identifier order, so that two moves
    // between them cannot deadlock
    try {
      return decideSteps.decide(DecideSteps.targetOfSeries(fromEventId, toEventId), () -> {
        logUnguardedClosings(fromEventId, toEventId, fromDate);
        return writeMovedExceptionalOccurrences(fromEventId, toEventId, fromDate, userIdentityId);
      });
    } catch (ResolveAgainException e) {
      throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
    }
  }

  private List<Long> writeMovedExceptionalOccurrences(long fromEventId,
                                                      long toEventId,
                                                      ZonedDateTime fromDate,
                                                      long userIdentityId) {
    Event fromSeries = agendaEventStorage.getEventById(fromEventId);
    Event toSeries = agendaEventStorage.getEventById(toEventId);
    checkSeriesSplit(fromSeries, toSeries);
    // The dates moved take the people the second series holds that the first
    // did not (applySeriesMembershipChange), on a date that is over as well,
    // where the attendee service decides nothing: refused before the first
    // write, as a split refuses it, when one of them is from outside the
    // platform and such a date stays open on its own
    checkExternalGuests(fromSeries, toSeries, attendeeService.getEventAttendees(toEventId).getEventAttendees(), fromDate);
    // The occurrence tolerance rather than the UTC day: on the night daylight
    // saving starts, two daily dates 23 hours apart can share a UTC day, and
    // the one before the split, which the first series keeps producing, would
    // move and be dropped by a continuation that does not produce it
    ZonedDateTime firstOccurrence = fromDate.minusHours(12);
    List<Long> movedIds = new ArrayList<>();
    for (Event row : readExceptionalOccurrences(fromEventId)) {
      long rowId = row.getId();
      if (row.getOccurrence() == null || row.getOccurrence().getId() == null
          || row.getOccurrence().getId().isBefore(firstOccurrence)) {
        continue;
      }
      row.setParentId(toEventId);
      row.setModifierId(userIdentityId);
      row.setUpdated(ZonedDateTime.now());
      agendaEventStorage.updateEvent(row);
      movedIds.add(rowId);
    }
    if (movedIds.isEmpty()) {
      return movedIds;
    }
    // The rows were cloned from the first series, so they are merged into the
    // second as a series change merges them, the first series standing for
    // "the series as it was" and the second for "the series as it is saved":
    // what was customised on a date is kept, what was not follows the second
    // series, and a day it does not produce is dropped. The first series'
    // lists are the reference the rows inherited from; the reminders compared
    // are the second series' own, so a row whose reminders differ from them is
    // kept rather than dropped — the safe side of that test.
    applySeriesChangeToExceptionalOccurrences(fromSeries,
                                              toSeries,
                                              attendeeService.getEventAttendees(fromEventId).getEventAttendees(),
                                              conferenceService.getEventConferences(fromEventId),
                                              userIdentityId);
    List<Long> keptIds = new ArrayList<>(movedIds);
    keptIds.retainAll(agendaEventStorage.getExceptionalOccurenceIds(toEventId));
    removeContinuationRowsOfMovedDates(toSeries, keptIds);
    LOG.info("Event {}: {} exceptional occurrence(s) dated from {} on moved under event {}, {} kept after the merge",
             fromEventId,
             movedIds.size(),
             fromDate,
             toEventId,
             keptIds.size());
    return keptIds;
  }

  /**
   * A move of dates under another series asks no confirmation of a closing:
   * its callers, an older client or an integrator splitting in three calls,
   * do not send one, and the split that replaces them asks it. Each date the
   * merge closes while people wait for a seat on it, which confirms them, is
   * logged instead.
   */
  private void logUnguardedClosings(long fromEventId, long toEventId, ZonedDateTime fromDate) {
    Event fromSeries = agendaEventStorage.getEventById(fromEventId);
    Event toSeries = agendaEventStorage.getEventById(toEventId);
    if (fromSeries == null || toSeries == null || fromSeries.getRecurrence() == null || toSeries.getRecurrence() == null) {
      return;
    }
    Calendar calendar = agendaCalendarService.getCalendarById(toSeries.getCalendarId());
    // Logged only: the dates a removal opens with their series are not read
    for (DateCapacity date : mergedDateCapacities(fromSeries, toSeries, calendar, fromDate, Collections.emptySet())) {
      if (closes(date.before(), date.after())
          && gainsSeats(SeatRule.capacityOf(date.before()), SeatRule.capacityOf(date.after()))
          && hasWaitingAttendees(date.before(), Collections.emptySet(), false)) {
        LOG.info("Event {}: moving its date {} under event {} closes it and confirms the people waiting, with no confirmation asked",
                 fromEventId,
                 date.before().getOccurrence().getId(),
                 toEventId);
      }
    }
  }

  /**
   * Refuses a move of dates between two events that are not two distinct
   * series of one calendar.
   *
   * @param fromSeries the series the dates move away from
   * @param toSeries the series receiving them
   */
  private static void checkSeriesSplit(Event fromSeries, Event toSeries) {
    if (fromSeries.getId() == toSeries.getId() || fromSeries.getRecurrence() == null || toSeries.getRecurrence() == null
        || fromSeries.getParentId() > 0 || toSeries.getParentId() > 0
        || fromSeries.getCalendarId() != toSeries.getCalendarId()) {
      throw new IllegalArgumentException(SERIES_SPLIT_NOT_ALLOWED);
    }
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public Event splitEvent(long seriesId,
                          EventSplit split,
                          ZonedDateTime splitFrom,
                          boolean sendInvitation,
                          boolean confirmClose,
                          long userIdentityId) throws IllegalAccessException, AgendaException {
    if (userIdentityId <= 0) {
      throw new IllegalArgumentException("userIdentityId is mandatory");
    }
    if (split == null || split.event() == null) {
      throw new IllegalArgumentException("Event is mandatory");
    }
    if (splitFrom == null) {
      throw new IllegalArgumentException(SERIES_SPLIT_NOT_ALLOWED);
    }
    checkCapacityValue(split.event().getCapacity());
    Event series = agendaEventStorage.getEventById(seriesId);
    if (series == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
    }
    // The continuation is created in the series' calendar, whatever the
    // change names: the right to create one there is asked as for any event
    Calendar calendar = agendaCalendarService.getCalendarById(series.getCalendarId());
    if (calendar == null) {
      throw new AgendaException(AgendaExceptionType.CALENDAR_NOT_FOUND);
    }
    if (!canUpdateEvent(series, userIdentityId) || !canCreateEvent(calendar, userIdentityId)) {
      throw new IllegalAccessException("User " + userIdentityId + " is not allowed to split event " + seriesId);
    }
    try {
      return decideSteps.<Event, IllegalAccessException, AgendaException> decide(DecideSteps.targetOfSeries(seriesId),
                                                                                 () -> writeSplit(seriesId,
                                                                                                  split,
                                                                                                  splitFrom,
                                                                                                  sendInvitation,
                                                                                                  confirmClose,
                                                                                                  calendar,
                                                                                                  userIdentityId));
    } catch (ResolveAgainException e) {
      throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
    }
  }

  /**
   * Splits a series in the decide step that locked it. Everything that may
   * refuse the split is decided before the first write; the writes follow in
   * an order where each finds what it needs: the continuation and its
   * attendees, then the dates customised from the split on, merged into it,
   * then the series shortened. A failure anywhere rolls all of them back.
   */
  private Event writeSplit(long seriesId,
                           EventSplit split,
                           ZonedDateTime requestedSplitFrom,
                           boolean sendInvitation,
                           boolean confirmClose,
                           Calendar calendar,
                           long userIdentityId) throws IllegalAccessException, AgendaException {
    Event series = agendaEventStorage.getEventById(seriesId);
    if (series == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
    }
    if (series.getRecurrence() == null || series.getParentId() > 0) {
      throw new IllegalArgumentException(SERIES_SPLIT_NOT_ALLOWED);
    }
    ZonedDateTime splitFrom = splitDateOf(series, requestedSplitFrom);
    Event continuation = toContinuation(series, split.event(), split.readZone(), splitFrom, calendar, userIdentityId);
    boolean keepsTheDates = keepsTheDates(series, continuation, splitFrom);
    Set<Long> removedIdentityIds = split.removedIdentityIds() == null ? Collections.emptySet() : split.removedIdentityIds();
    List<Long> addedIdentityIds = split.addedIdentityIds() == null ? Collections.emptyList() : split.addedIdentityIds();
    List<EventAttendee> rows = continuationRows(seriesId, splitFrom, addedIdentityIds, removedIdentityIds);
    // Every refusal comes before the first write
    checkSplitCapacity(series, continuation, rows, keepsTheDates, removedIdentityIds, splitFrom, confirmClose, calendar);
    checkExternalGuests(series, continuation, rows, splitFrom);
    // The links the request names are checked like any other save's. With
    // none named, the continuation takes the series' links as each of its
    // dates does; AgendaEventConferenceServiceImpl#getEventConferences never
    // returns a link that runs a script
    List<EventConference> continuationConferences = split.conferences() == null ? conferenceService.getEventConferences(seriesId)
                                                                                : split.conferences();
    checkConferenceUrls(continuationConferences);

    if (keepsTheDates && SeatRule.capacityOf(continuation) == SeatRule.capacityOf(series)) {
      // The same dates under the same limit: a date already full stays so,
      // and is not reported as reached again
      continuation.setCapacityReachedDate(series.getCapacityReachedDate());
    }
    long continuationId = agendaEventStorage.createEvent(continuation).getId();
    decideSteps.joinInsertedEvent(continuationId);
    createOrUpdateEventProperties(eventProperties(seriesId), agendaEventStorage.getEventById(continuationId));
    Event createdEvent = readCreatedEvent(continuationId, continuation.getTimeZoneId(), userIdentityId);
    conferenceService.saveEventConferences(continuationId, copiesOf(continuationConferences));

    AgendaEventModification eventModifications = new AgendaEventModification(continuationId,
                                                                              createdEvent.getCalendarId(),
                                                                              userIdentityId);
    eventModifications.addModificationType(AgendaEventModificationType.ADDED);
    eventModifications.addModificationType(AgendaEventModificationType.SPLIT);
    if (keepsTheDates) {
      // Every answer and every place on the waiting list is carried over
      saveContinuationRows(continuationId, rows);
    } else {
      // Tells a listener that the split moves its dates: the continuation
      // names neither the series nor the split date
      eventModifications.setFormerStart(splitFrom);
      eventModifications.setFormerEnd(splitFrom.plus(Duration.between(series.getStart(), series.getEnd())));
      // A new date is a new question (D19): every answer but the user's starts
      // over, the waiting list included; the user's own Yes takes a seat
      attendeeService.saveEventAttendees(createdEvent,
                                         startedOver(rows, userIdentityId),
                                         userIdentityId,
                                         sendInvitation,
                                         false,
                                         eventModifications);
    }
    saveContinuationReminders(seriesId, createdEvent, rows, keepsTheDates, split.reminders(), splitFrom, userIdentityId);

    writeMovedExceptionalOccurrences(seriesId, continuationId, splitFrom, userIdentityId);
    if (keepsTheDates) {
      // The waiting list takes the seats the change frees, once the customised
      // dates are under the continuation: a date with a row of its own decides
      // its seats there
      promoteWaitingAttendees(continuationId);
      if (SeatRule.capacityOf(continuation) != SeatRule.capacityOf(series)) {
        // The same dates under a new limit: the mark is written from the
        // answers carried over, reporting nothing (D7)
        writeCapacityReachedDate(continuationId);
      }
    }
    shortenSeries(series, continuationId, splitFrom, userIdentityId);

    // Published once the step commits. The answers are already carried over
    // or started over: the listener that starts them over on a creation
    // skips a split
    if (createdEvent.getStatus() == EventStatus.TENTATIVE) {
      Utils.broadcastEvent(listenerService, Utils.POST_CREATE_AGENDA_EVENT_POLL, eventModifications, null);
    } else if (createdEvent.getStatus() == EventStatus.CONFIRMED) {
      Utils.broadcastEvent(listenerService, Utils.POST_CREATE_AGENDA_EVENT_EVENT, eventModifications, null);
    }
    if (keepsTheDates && sendInvitation) {
      // Nobody who answered is asked to answer again: every participant is
      // told the event changed, the ones the change adds included (G5)
      AgendaEventModification update = new AgendaEventModification(continuationId,
                                                                    createdEvent.getCalendarId(),
                                                                    userIdentityId);
      update.addModificationType(AgendaEventModificationType.UPDATED);
      update.addModificationType(AgendaEventModificationType.SPLIT);
      attendeeService.sendInvitations(createdEvent,
                                      onePerIdentity(attendeeService.getEventAttendees(continuationId).getEventAttendees()),
                                      update);
    }
    notifyOwnerOfEditorChange(createdEvent,
                              userIdentityId,
                              CalendarEditorChangeKind.ADDED,
                              writeRightOf(createdEvent, userIdentityId));
    return createdEvent;
  }

  /**
   * @param series the series split, as read under its lock
   * @param splitFrom the occurrence id a split was asked from
   * @return the occurrence id of the series' date it designates, normalised
   *         once
   * @throws IllegalArgumentException when it designates no date of the
   *           series, or its first one, which a whole-series change covers
   */
  private ZonedDateTime splitDateOf(Event series, ZonedDateTime splitFrom) {
    ZoneId zone = series.getTimeZoneId() == null ? ZoneOffset.UTC : series.getTimeZoneId();
    ZonedDateTime occurrenceId = Utils.getOccurrenceId(series.isAllDay(), splitFrom, zone);
    LocalDate day = Utils.getSeriesDate(series, occurrenceId);
    ZonedDateTime firstDate = new SeriesDates(series,
                                              () -> agendaEventStorage.getExceptionalOccurrences(series.getId()),
                                              ZonedDateTime.now(ZoneOffset.UTC)).firstDate();
    return Utils.getOccurrences(series, day.minusDays(1), day.plusDays(1), 0)
                .stream()
                .map(occurrence -> occurrence.getOccurrence().getId())
                .filter(date -> Utils.isSameSeriesDate(series, date, occurrenceId)
                    && !Utils.isSameSeriesDate(series, date, firstDate) && date.isAfter(firstDate))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(SERIES_SPLIT_NOT_ALLOWED));
  }

  /**
   * The series continuing a series from a date on: the series itself, with
   * the fields the change edits. Its creator, calendar and status stay the
   * series'; its participant permissions, open flag and limit are resolved
   * against the series as an update resolves them, so that an editor who is
   * not the creator neither raises a permission nor keeps the invite one
   * while opening the event. A count the change keeps becomes the count of
   * the dates left from the split on, the dates cancelled or customised
   * before it included, so that the two series hold as many dates as the
   * series did.
   */
  private Event toContinuation(Event series,
                               Event edits,
                               ZoneId readZone,
                               ZonedDateTime splitFrom,
                               Calendar calendar,
                               long userIdentityId) throws AgendaException {
    Event edited = series.clone();
    edited.setSummary(ObjectUtils.firstNonNull(edits.getSummary(), series.getSummary()));
    edited.setDescription(ObjectUtils.firstNonNull(edits.getDescription(), series.getDescription()));
    edited.setLocation(ObjectUtils.firstNonNull(edits.getLocation(), series.getLocation()));
    // The zone the series was read in, like no zone, is not one the user
    // chose: the continuation keeps the series' own, or its dates would move
    boolean writtenInReadZone = readZone != null
        && (edits.getTimeZoneId() == null || readZone.normalized().equals(edits.getTimeZoneId().normalized()));
    edited.setTimeZoneId(edits.getTimeZoneId() == null || writtenInReadZone ? series.getTimeZoneId() : edits.getTimeZoneId());
    if (edits.getStart() != null && edits.getEnd() != null) {
      edited.setStart(edits.getStart());
      edited.setEnd(edits.getEnd());
      edited.setAllDay(edits.isAllDay());
      adjustEventDatesForWrite(edited);
    } else {
      // No date given: the continuation starts on the split date, at the
      // series' times
      edited.setStart(splitFrom);
      edited.setEnd(splitFrom.plus(Duration.between(series.getStart(), series.getEnd())));
    }
    if (edited.getStart().isAfter(edited.getEnd())) {
      throw new AgendaException(AgendaExceptionType.EVENT_START_DATE_BEFORE_END_DATE);
    }
    EventRecurrence recurrence = edits.getRecurrence() == null ? series.getRecurrence().clone()
                                                               : edits.getRecurrence().clone();
    if (recurrence.getFrequency() == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_RECURRENCE_FREQUENCY_MANDATORY);
    }
    if (recurrence.getInterval() <= 0) {
      throw new AgendaException(AgendaExceptionType.EVENT_RECURRENCE_INTERVAL_MANDATORY);
    }
    if (edits.getRecurrence() == null) {
      // The series' own rule follows a first date moved to another day, in
      // the shapes Utils#movePatternDay moves: the day of the split date moves,
      // among the others the rule names
      Utils.movePatternDay(recurrence, Utils.getSeriesDate(series, splitFrom), firstDayOf(edited), true);
    } else if (writtenInReadZone) {
      // A rule the event form derives from the date names its day as the
      // date falls in the zone it was read in, which the series' zone may
      // date otherwise; a list of weekdays names the event's own
      Utils.movePatternDay(recurrence, dayIn(edited, readZone), firstDayOf(edited), false);
    }
    int seriesCount = series.getRecurrence().getCount();
    if (seriesCount > 0 && recurrence.getCount() == seriesCount) {
      recurrence.setCount(seriesCount - datesBefore(series, splitFrom));
      recurrence.setUntil(null);
    }
    recurrence.setId(0);
    edited.setRecurrence(recurrence);
    edited.setOpen(edits.getOpen());
    edited.setCapacity(edits.getCapacity());
    edited.setAllowAttendeeToUpdate(edits.isAllowAttendeeToUpdate());
    edited.setAllowAttendeeToInvite(edits.isAllowAttendeeToInvite());

    Event continuation = toEventToUpdate(edited, series, calendar, userIdentityId);
    continuation.setId(0);
    continuation.setParentId(0);
    continuation.setOccurrence(null);
    continuation.setCreated(ZonedDateTime.now());
    continuation.setUpdated(null);
    continuation.setModifierId(0);
    return continuation;
  }

  /**
   * @return the day an event starts on, in its own zone; an all-day event's
   *         start is that day at midnight UTC
   */
  private static LocalDate firstDayOf(Event event) {
    return dayIn(event, zoneOf(event));
  }

  /**
   * @return the day an event starts on in the zone given; an all-day event's
   *         start is its day, whatever the zone
   */
  private static LocalDate dayIn(Event event, ZoneId zone) {
    return event.isAllDay() ? event.getStart().toLocalDate() : event.getStart().withZoneSameInstant(zone).toLocalDate();
  }

  /**
   * @return the zone of an event, UTC when it has none, in its normalised
   *         form: {@code UTC} and {@code Z} are one zone
   */
  private static ZoneId zoneOf(Event event) {
    return (event.getTimeZoneId() == null ? ZoneOffset.UTC : event.getTimeZoneId()).normalized();
  }

  /**
   * @return the number of dates the rule of a series produces before a date of
   *         it, cancelled or customised ones included
   */
  private static int datesBefore(Event series, ZonedDateTime splitFrom) {
    ZoneId zone = series.getTimeZoneId() == null ? ZoneOffset.UTC : series.getTimeZoneId();
    LocalDate firstDay = Utils.getSeriesDate(series, Utils.getOccurrenceId(series.isAllDay(), series.getStart(), zone));
    return (int) Utils.getOccurrences(series, firstDay, Utils.getSeriesDate(series, splitFrom), 0)
                      .stream()
                      .filter(occurrence -> occurrence.getOccurrence().getId().isBefore(splitFrom))
                      .count();
  }

  /**
   * Whether a continuation keeps the dates of the series from the split on:
   * its first date is the split date, and it keeps the series' times,
   * duration, time zone, all-day flag and recurrence pattern. Its end, or
   * its count, may differ: it ends sooner or later, and the dates it keeps
   * keep their answers.
   */
  private static boolean keepsTheDates(Event series, Event continuation, ZonedDateTime splitFrom) {
    ZoneId zone = series.getTimeZoneId() == null ? ZoneOffset.UTC : series.getTimeZoneId();
    return series.isAllDay() == continuation.isAllDay()
        && zoneOf(series).equals(zoneOf(continuation))
        && Utils.getOccurrenceId(continuation.isAllDay(), continuation.getStart(), zone).isEqual(splitFrom)
        && Duration.between(series.getStart(), series.getEnd())
                   .equals(Duration.between(continuation.getStart(), continuation.getEnd()))
        && hasSamePattern(series.getRecurrence(), continuation.getRecurrence());
  }

  /**
   * Compares two recurrences field by field, never as a whole: their equality
   * also compares their identifiers, rules, ends and counts, which differ
   * between a series and its continuation by construction. The lists are
   * compared as sets, a missing one being an empty one.
   */
  private static boolean hasSamePattern(EventRecurrence recurrence, EventRecurrence other) {
    return recurrence.getFrequency() == other.getFrequency() && recurrence.getInterval() == other.getInterval()
        && hasSameValues(recurrence.getBySecond(), other.getBySecond())
        && hasSameValues(recurrence.getByMinute(), other.getByMinute())
        && hasSameValues(recurrence.getByHour(), other.getByHour())
        && hasSameValues(recurrence.getByDay(), other.getByDay())
        && hasSameValues(recurrence.getByMonthDay(), other.getByMonthDay())
        && hasSameValues(recurrence.getByYearDay(), other.getByYearDay())
        && hasSameValues(recurrence.getByWeekNo(), other.getByWeekNo())
        && hasSameValues(recurrence.getByMonth(), other.getByMonth())
        && hasSameValues(recurrence.getBySetPos(), other.getBySetPos());
  }

  private static boolean hasSameValues(List<String> values, List<String> otherValues) {
    return new HashSet<>(values == null ? Collections.emptyList() : values).equals(new HashSet<>(otherValues == null ? Collections.emptyList()
                                                                                                                      : otherValues));
  }

  /**
   * Refuses a split whose limits are below the Yes answers they keep, or
   * that closes the event while people wait for a seat and is not
   * confirmed. The continuation counts when it keeps the dates, the answers
   * then being carried over; the dates customised from the split on count
   * as the merge into the continuation leaves them.
   */
  private void checkSplitCapacity(Event series,
                                  Event continuation,
                                  List<EventAttendee> rows,
                                  boolean keepsTheDates,
                                  Set<Long> removedIdentityIds,
                                  ZonedDateTime splitFrom,
                                  boolean confirmClose,
                                  Calendar calendar) {
    int capacity = SeatRule.capacityOf(continuation);
    LocalDate blockingDate = null;
    boolean confirmsWaitingList = false;
    if (keepsTheDates) {
      if (tightens(SeatRule.capacityOf(series), capacity)) {
        blockingDate = firstDateBelowFloor(series, rowsAnswering(rows, EventAttendeeResponse.ACCEPTED), splitFrom, capacity);
      }
      confirmsWaitingList = closes(series, continuation) && waitsFrom(series, rows, splitFrom);
    }
    for (DateCapacity date : mergedDateCapacities(series, continuation, calendar, splitFrom, removedIdentityIds)) {
      int dateCapacity = SeatRule.capacityOf(date.after());
      if (tightens(SeatRule.capacityOf(date.before()), dateCapacity)
          && isBelowPoolFloor(date.before().getId(), dateCapacity, removedIdentityIds)) {
        LocalDate day = dayOf(series, date.before());
        blockingDate = blockingDate == null || day.isBefore(blockingDate) ? day : blockingDate;
      }
      confirmsWaitingList = confirmsWaitingList
          || closes(date.before(), date.after())
              && gainsSeats(SeatRule.capacityOf(date.before()), SeatRule.capacityOf(date.after()))
              && hasWaitingAttendees(date.before(), removedIdentityIds, false);
    }
    if (blockingDate != null) {
      throw new CapacityBelowAcceptedException(blockingDate);
    }
    if (confirmsWaitingList && !confirmClose) {
      throw new IllegalArgumentException(CAPACITY_CLOSE_NEEDS_CONFIRMATION);
    }
  }

  /**
   * @return whether one of the rows carried over waits for a seat at a date
   *         from the split on, still to come and with no row of its own
   */
  private boolean waitsFrom(Event series, List<EventAttendee> rows, ZonedDateTime splitFrom) {
    List<EventAttendee> waitingRows = rowsAnswering(rows, EventAttendeeResponse.WAITING);
    if (waitingRows.isEmpty()) {
      return false;
    }
    SeriesDates seriesDates = new SeriesDates(series,
                                              () -> agendaEventStorage.getExceptionalOccurrences(series.getId()),
                                              ZonedDateTime.now(ZoneOffset.UTC));
    return waitingRows.stream()
                      .anyMatch(row -> seriesDates.firstCountedDate(row.getFromOccurrenceId() == null ? splitFrom
                                                                                                      : row.getFromOccurrenceId(),
                                                                    row.getUntilOccurrenceId()) != null);
  }

  private static List<EventAttendee> rowsAnswering(List<EventAttendee> rows, EventAttendeeResponse response) {
    return rows.stream().filter(row -> row.getResponse() == response).toList();
  }

  /**
   * @return one attendee per identity, answering nothing but the user's Yes
   */
  private static List<EventAttendee> startedOver(List<EventAttendee> rows, long userIdentityId) {
    return rows.stream()
               .map(EventAttendee::getIdentityId)
               .distinct()
               .map(identityId -> new EventAttendee(0,
                                                    identityId,
                                                    identityId == userIdentityId ? EventAttendeeResponse.ACCEPTED
                                                                                 : EventAttendeeResponse.NEEDS_ACTION))
               .toList();
  }

  /**
   * @return the first row of each identity, so that an attendee holding
   *         several rows of a series is notified once
   */
  private static List<EventAttendee> onePerIdentity(List<EventAttendee> rows) {
    Map<Long, EventAttendee> attendees = new LinkedHashMap<>();
    rows.forEach(row -> attendees.putIfAbsent(row.getIdentityId(), row));
    return new ArrayList<>(attendees.values());
  }

  private static List<EventConference> copiesOf(List<EventConference> conferences) {
    return conferences.stream().map(conference -> {
      EventConference copy = conference.clone();
      copy.setId(0);
      return copy;
    }).toList();
  }

  /**
   * @return the properties stored for an event, empty when it has none
   */
  private Map<String, String> eventProperties(long eventId) {
    List<MetadataItem> metadataItems =
                                     metadataService.getMetadataItemsByMetadataAndObject(EVENT_METADATA_KEY,
                                                                                         new MetadataObject(EVENT_METADATA_NAME,
                                                                                                            String.valueOf(eventId)));
    if (CollectionUtils.isEmpty(metadataItems) || metadataItems.getFirst().getProperties() == null) {
      return new HashMap<>();
    }
    return new HashMap<>(metadataItems.getFirst().getProperties());
  }

  /**
   * The reminders of the continuation. The user keeps the reminders they
   * hold on the series from the split on, as does, when the continuation
   * keeps the dates, each attendee carried over; when it moves them, the
   * others have no answer left, and no reminder. The reminders the change
   * gives replace the user's.
   */
  private void saveContinuationReminders(long seriesId,
                                         Event continuation,
                                         List<EventAttendee> rows,
                                         boolean keepsTheDates,
                                         List<EventReminder> userReminders,
                                         ZonedDateTime splitFrom,
                                         long userIdentityId) {
    Set<Long> receiverIds = new HashSet<>();
    receiverIds.add(userIdentityId);
    if (keepsTheDates) {
      rows.forEach(row -> receiverIds.add(row.getIdentityId()));
    }
    List<EventReminder> reminders = new ArrayList<>();
    for (EventReminder reminder : reminderService.getEventReminders(seriesId)) {
      ZonedDateTime until = reminder.getUntilOccurrenceId();
      if (!receiverIds.contains(reminder.getReceiverId()) || until != null && !until.isAfter(splitFrom)
          || userReminders != null && reminder.getReceiverId() == userIdentityId) {
        continue;
      }
      EventReminder copy = reminder.clone();
      copy.setId(0);
      copy.setEventId(continuation.getId());
      if (copy.getFromOccurrenceId() != null && !copy.getFromOccurrenceId().isAfter(splitFrom)) {
        copy.setFromOccurrenceId(null);
      }
      reminders.add(copy);
    }
    if (userReminders != null) {
      for (EventReminder reminder : userReminders) {
        EventReminder copy = reminder.clone();
        copy.setId(0);
        copy.setEventId(continuation.getId());
        copy.setReceiverId(userIdentityId);
        copy.setFromOccurrenceId(null);
        copy.setUntilOccurrenceId(null);
        reminders.add(copy);
      }
    }
    if (!reminders.isEmpty()) {
      reminderService.saveEventReminders(continuation, reminders);
    }
  }

  /**
   * Ends a split series the day before its continuation starts, in its own
   * zone: its count goes, the count winning over the end, and the rows of
   * its attendees end at the split date. The change is published as an
   * update of the series, which names the continuation.
   */
  private void shortenSeries(Event series, long continuationId, ZonedDateTime splitFrom, long userIdentityId) {
    Event shortened = series.clone();
    EventRecurrence recurrence = series.getRecurrence().clone();
    recurrence.setCount(0);
    recurrence.setUntil(Utils.getSeriesDate(series, splitFrom).minusDays(1));
    recurrence.setRrule(Utils.getICalendarRecur(recurrence, series.getTimeZoneId()).toString());
    shortened.setRecurrence(recurrence);
    shortened.setModifierId(userIdentityId);
    shortened.setUpdated(ZonedDateTime.now());

    AgendaEventModification eventModifications = new AgendaEventModification(series.getId(),
                                                                             series.getCalendarId(),
                                                                             userIdentityId);
    eventModifications.addModificationType(AgendaEventModificationType.UPDATED);
    Utils.detectEventModifiedFields(shortened, series, eventModifications);
    eventModifications.setFollowingEventId(continuationId);
    // Read before the rows that start from the split on are removed
    eventModifications.setRemovedIdentityIds(leftOut(attendeeService.getEventAttendees(series.getId()).getEventAttendees(),
                                                     attendeeService.getEventAttendees(continuationId).getEventAttendees()));
    Event updatedEvent = agendaEventStorage.updateEvent(shortened);
    endSeriesRowsAt(series.getId(), splitFrom);
    Utils.broadcastEvent(listenerService,
                         Utils.POST_UPDATE_AGENDA_EVENT_EVENT,
                         eventModifications,
                         attendeeService.getEventAttendees(series.getId()));
    notifyOwnerOfEditorChange(updatedEvent,
                              userIdentityId,
                              CalendarEditorChangeKind.CHANGED,
                              writeRightOf(updatedEvent, userIdentityId));
  }

  /**
   * Reads the exceptional occurrences of a series, ordered by start date.
   * While a decide step runs, they are read after its lock in one query, the
   * event cache being bypassed anyway; otherwise each through the cache.
   *
   * @param seriesId the series technical identifier
   * @return its exceptional occurrences
   */
  private List<Event> readExceptionalOccurrences(long seriesId) {
    if (DecideContext.current() != null) {
      return agendaEventStorage.getExceptionalOccurrences(seriesId);
    }
    return agendaEventStorage.getExceptionalOccurenceIds(seriesId)
                             .stream()
                             .map(agendaEventStorage::getEventById)
                             .filter(Objects::nonNull)
                             .toList();
  }

  /**
   * After a split, one row per date under the continuing series. The series
   * may already hold its own row for a date a kept row moved to: its creation
   * broadcasts {@code exo.agenda.event.created}, and the reminder computing
   * listener, which runs inline, materialises its next days. That row is
   * deleted when it carries nothing of its own against the continuing series,
   * which a fresh materialisation never does; otherwise both are left, logged,
   * since the endpoint may be called again on a retry, when that row may
   * already hold an answer. Done after the merge, not before the move: a moved
   * row with nothing of its own is dropped by the merge, and the date then
   * keeps the continuation's row, from which its reminders are sent.
   */
  private void removeContinuationRowsOfMovedDates(Event toSeries, List<Long> keptIds) {
    if (keptIds.isEmpty()) {
      return;
    }
    List<Event> keptRows = keptIds.stream().map(agendaEventStorage::getEventById).filter(Objects::nonNull).toList();
    OccurrenceLists seriesLists = null;
    for (Event other : readExceptionalOccurrences(toSeries.getId())) {
      long otherId = other.getId();
      if (keptIds.contains(otherId) || other.getOccurrence() == null || other.getOccurrence().getId() == null) {
        continue;
      }
      ZonedDateTime otherOccurrenceId = other.getOccurrence().getId();
      Event keptRow = keptRows.stream()
                              .filter(row -> row.getOccurrence() != null && row.getOccurrence().getId() != null
                                  && isSameOccurrenceDate(otherOccurrenceId, row.getOccurrence().getId()))
                              .findFirst()
                              .orElse(null);
      if (keptRow == null) {
        continue;
      }
      if (seriesLists == null) {
        seriesLists = new OccurrenceLists(attendeeService.getEventAttendees(toSeries.getId()).getEventAttendees(),
                                          conferenceService.getEventConferences(toSeries.getId()),
                                          reminderService.getEventReminders(toSeries.getId()));
      }
      OccurrenceLists otherLists = new OccurrenceLists(attendeeService.getEventAttendees(otherId).getEventAttendees(),
                                                       conferenceService.getEventConferences(otherId),
                                                       reminderService.getEventReminders(otherId));
      if (carriesUserIntent(other, toSeries, otherOccurrenceId, otherLists, seriesLists)) {
        LOG.warn("Event {}: the exceptional occurrence {} moved there for {} meets the series' own occurrence {}, which carries changes of its own; both are kept",
                 toSeries.getId(),
                 keptRow.getId(),
                 otherOccurrenceId,
                 otherId);
        continue;
      }
      LOG.debug("Event {}: dropping its own exceptional occurrence {} for {}, the occurrence {} moved there takes its date",
                toSeries.getId(),
                otherId,
                otherOccurrenceId,
                keptRow.getId());
      agendaEventStorage.deleteEventAfterRead(otherId);
    }
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public Event saveEventExceptionalOccurrence(long eventId, ZonedDateTime occurrenceId) throws AgendaException {
    // The date's row is found or created under the series' lock, so that two
    // first writes on one date end on the same row
    try {
      return decideSteps.decide(DecideSteps.targetOfSeries(eventId),
                                () -> findOrCreateEventExceptionalOccurrence(eventId, occurrenceId));
    } catch (ResolveAgainException e) {
      throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
    }
  }

  private Event findOrCreateEventExceptionalOccurrence(long eventId, ZonedDateTime occurrenceId) throws AgendaException {
    Event parentEvent = agendaEventStorage.getEventById(eventId);
    if (parentEvent != null && parentEvent.getRecurrence() != null && occurrenceId != null) {
      occurrenceId = Utils.getOccurrenceId(parentEvent.isAllDay(), occurrenceId, parentEvent.getTimeZoneId());
    }
    Event exceptionalOccurrenceEvent = occurrenceId == null || parentEvent == null ? null
                                                                                 : agendaEventStorage.findExceptionalOccurrence(parentEvent,
                                                                                                                                occurrenceId);
    if (exceptionalOccurrenceEvent != null) {
      return exceptionalOccurrenceEvent;
    }

    List<EventAttendee> attendees = attendeesOfDate(attendeeService.getEventAttendees(eventId), occurrenceId);
    cleanupAttendeeIds(attendees);
    // Here the platform copies the series' stored links to the new date itself,
    // whoever asked for the date. A save posted by a client, the copy of a
    // series included, is checked like any other in createEvent;
    // AgendaEventConferenceServiceImpl#getEventConferences never returns a link
    // that runs a script
    List<EventConference> conferences = conferenceService.getEventConferences(eventId);
    cleanupConferenceIds(conferences);
    List<EventReminder> reminders = reminderService.getEventReminders(eventId);
    cleanupReminderIds(reminders);

    return createEventExceptionalOccurrence(eventId,
                                            attendees,
                                            conferences,
                                            reminders,
                                            occurrenceId);
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public Event createEventExceptionalOccurrence(long eventId,
                                                List<EventAttendee> attendees,
                                                List<EventConference> conferences,
                                                List<EventReminder> reminders,
                                                ZonedDateTime occurrenceId) throws AgendaException {
    try {
      return decideSteps.decide(DecideSteps.targetOfSeries(eventId),
                                () -> writeEventExceptionalOccurrence(eventId, attendees, conferences, reminders, occurrenceId));
    } catch (ResolveAgainException e) {
      throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
    }
  }

  private Event writeEventExceptionalOccurrence(long eventId,
                                                List<EventAttendee> attendees,
                                                List<EventConference> conferences,
                                                List<EventReminder> reminders,
                                                ZonedDateTime occurrenceId) throws AgendaException {
    Event parentEvent = agendaEventStorage.getEventById(eventId);
    if (parentEvent == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
    }
    if (parentEvent.getRecurrence() == null) {
      throw new IllegalStateException("Event with id " + eventId + " isn't a recurrent event");
    }
    checkConferenceUrls(conferences);

    boolean allDay = parentEvent.isAllDay();
    occurrenceId = Utils.getOccurrenceId(allDay, occurrenceId, parentEvent.getTimeZoneId());
    LocalDate occurrenceDateUTC = occurrenceId.toLocalDate();
    LocalDate overallStartDate = parentEvent.getRecurrence()
                                            .getOverallStart()
                                            .withZoneSameInstant(ZoneOffset.UTC)
                                            .toLocalDate();
    if (overallStartDate.minusDays(1).isAfter(occurrenceDateUTC)) {
      throw new IllegalStateException("Event with id " + eventId + " doesn't have an occurrence with id " + occurrenceDateUTC
          + ". Recurrent Event overall start equals to " + overallStartDate);
    }
    ZonedDateTime overallEnd = parentEvent.getRecurrence().getOverallEnd();
    LocalDate overAllEndDate = overallEnd == null ? null
                                                  : overallEnd.withZoneSameInstant(ZoneOffset.UTC)
                                                              .toLocalDate();
    if (overAllEndDate != null && overAllEndDate.isBefore(occurrenceDateUTC)) {
      throw new IllegalStateException("Event with id " + eventId + " doesn't have an occurrence with id " + occurrenceId);
    }
    // A date keeps one row: asked for a date that already has its own, under
    // the lock of the series, the creation returns it
    Event existingOccurrence = agendaEventStorage.findExceptionalOccurrence(parentEvent, occurrenceId);
    if (existingOccurrence != null) {
      return existingOccurrence;
    }

    Event exceptionalEvent = parentEvent.clone();
    exceptionalEvent.setId(0);
    exceptionalEvent.setParentId(parentEvent.getId());
    exceptionalEvent.setRecurrence(null);
    exceptionalEvent.setOccurrence(new EventOccurrence(occurrenceId, true, false));
    // The open flag is inherited from the series like every other property of
    // the clone, and may then be changed on this date alone (US06). It stays in
    // step with its series through applySeriesChangeToExceptionalOccurrences
    // until somebody changes it here.
    // The capacity is inherited the same way: the new row becomes its date's
    // own pool. Whether that pool has reached it is a fact about this date,
    // never the series' marker, which another date may have set: computed
    // from the answers copied, and reported to nobody, since no answer
    // filled it. The answer filling it later is reported through the series
    // while the row is confirmed, holds the series' limit and the date is
    // not over, the date being one the series carries (D21); a limit of its
    // own, or the date cancelled or over, makes it report on its own.
    int capacity = SeatRule.capacityOf(exceptionalEvent);
    boolean full = capacity > 0 && exceptionalEvent.getStatus() == EventStatus.CONFIRMED && attendees != null
        && SeatRule.acceptedAt(attendees, null, 0) >= capacity;
    exceptionalEvent.setCapacityReachedDate(full ? ZonedDateTime.now(ZoneOffset.UTC) : null);
    anchorOccurrenceDatesOnSeries(parentEvent, exceptionalEvent, occurrenceId);
    exceptionalEvent = agendaEventStorage.createEvent(exceptionalEvent);
    long exceptionalEventId = exceptionalEvent.getId();

    if (conferences != null && !conferences.isEmpty()) {
      conferences.forEach(conference -> {
        conference.setId(0);
        conference.setEventId(exceptionalEventId);
      });
      conferenceService.saveEventConferences(exceptionalEventId, conferences);
    }
    if (reminders != null && !reminders.isEmpty()) {
      reminders.forEach(reminder -> {
        reminder.setId(0);
        reminder.setEventId(exceptionalEventId);
      });

      reminderService.saveEventReminders(exceptionalEvent, reminders);
    }
    if (attendees != null && !attendees.isEmpty()) {
      attendees.forEach(attendee -> {
        attendee.setId(0);
        attendee.setEventId(exceptionalEventId);
      });
      attendeeService.saveEventAttendees(exceptionalEvent,
                                         attendees,
                                         0,
                                         false,
                                         exceptionalEvent.getStatus() != EventStatus.CONFIRMED,
                                         null);
    }
    return exceptionalEvent;
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public Event updateEvent(Event event,
                           List<EventAttendee> attendees,
                           List<EventConference> conferences,
                           List<EventReminder> reminders,
                           List<EventDateOption> dateOptions,
                           RemoteEvent remoteEvent,
                           boolean sendInvitation,
                           boolean confirmClose,
                           long userIdentityId) throws AgendaException, IllegalAccessException {
    if (userIdentityId <= 0) {
      throw new IllegalArgumentException("userIdentityId is mandatory");
    }
    if (event == null) {
      throw new IllegalArgumentException("Event is null");
    }
    if (event.getId() <= 0) {
      throw new IllegalArgumentException("Event id must not be null");
    }
    long calendarId = event.getCalendarId();
    if (calendarId <= 0) {
      throw new IllegalArgumentException("Event calendar id must be positive");
    }

    if (dateOptions != null) {
      // Ensure that dateOptions is modifiable
      dateOptions = new ArrayList<>(dateOptions);

      checkAndComputeDateOptions(event, dateOptions);
    }

    if (event.getStart() == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_START_DATE_MANDATORY);
    }
    if (event.getEnd() == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_END_DATE_MANDATORY);
    }
    if (event.getStart().isAfter(event.getEnd())) {
      throw new AgendaException(AgendaExceptionType.EVENT_START_DATE_BEFORE_END_DATE);
    }
    if (event.getParentId() == event.getId()) {
      throw new AgendaException(AgendaExceptionType.EVENT_CYCLIC_DEPENDENCY);
    }
    if (event.getStatus() == null) {
      event.setStatus(EventStatus.CONFIRMED);
    }

    EventRecurrence recurrence = event.getRecurrence();
    if (recurrence != null) {
      if (recurrence.getFrequency() == null) {
        throw new AgendaException(AgendaExceptionType.EVENT_RECURRENCE_FREQUENCY_MANDATORY);
      }
      if (recurrence.getInterval() <= 0) {
        throw new AgendaException(AgendaExceptionType.EVENT_RECURRENCE_INTERVAL_MANDATORY);
      }
    }
    checkCapacityValue(event.getCapacity());

    Identity userIdentity = identityManager.getIdentity(String.valueOf(userIdentityId));
    if (userIdentity == null) {
      throw new IllegalAccessException("User '" + userIdentityId + "' doesn't exist");
    }

    Calendar calendar = agendaCalendarService.getCalendarById(calendarId);
    if (calendar == null) {
      throw new AgendaException(AgendaExceptionType.CALENDAR_NOT_FOUND);
    }

    long eventId = event.getId();
    Event storedEvent = getEventById(eventId);
    if (storedEvent == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
    }

    if (!canUpdateEvent(storedEvent, userIdentityId)) {
      throw new IllegalAccessException("User '" + userIdentityId + "' can't update event " + eventId);
    }

    checkCanMoveEvent(storedEvent, calendar, userIdentityId);
    // Before the event is written, and on the links it does not hold yet, as
    // saveEventConferences checks them
    if (conferences != null) {
      List<EventConference> newConferences = new ArrayList<>(conferences);
      newConferences.removeAll(conferenceService.getEventConferences(eventId));
      checkConferenceUrls(newConferences);
    }

    if (event.getVisibility() == null) {
      // Not stated keeps what is stored, never DEFAULT: visibility decides what
      // the calendar-link feed publishes, and a caller that builds its Event
      // from scratch (caldav-integration's inbound sync) must not un-mask a
      // PRIVATE event by omission. An explicit reset goes through
      // updateEventFields, which states DEFAULT itself.
      event.setVisibility(storedEvent.getVisibility() == null ? EventVisibility.DEFAULT : storedEvent.getVisibility());
    }
    if (event.getAvailability() == null) {
      // The same for the availability, the other half of the form's row: an
      // omission must not turn an event the user marked Free back into Busy,
      // in eXo and in the published feed's TRANSP.
      event.setAvailability(storedEvent.getAvailability() == null ? EventAvailability.DEFAULT
                                                                  : storedEvent.getAvailability());
    }

    EventOccurrence occurrence = event.getOccurrence();
    if (occurrence != null && occurrence.getId() != null) {
      event.setRecurrence(null);
    }

    adjustEventDatesForWrite(event);

    boolean decidesCapacity = reachesCapacity(storedEvent, toEventToUpdate(event, storedEvent, calendar, userIdentityId));
    EventSave save = new EventSave(attendees,
                                   conferences,
                                   reminders,
                                   dateOptions,
                                   remoteEvent,
                                   sendInvitation,
                                   confirmClose,
                                   decidesCapacity);
    if (!decidesCapacity) {
      return writeUpdatedEvent(event, storedEvent, save, calendar, userIdentityId);
    }
    // An event that holds a limit, or whose save gives it one, is saved in one
    // decide step: the limit, the waiting list a closing confirms and the
    // promotions are decided on the rows as locked, every refusal before the
    // first write
    try {
      return decideSteps.<Event, AgendaException, IllegalAccessException> resolvingAgainOnce(() -> {
        Event resolvedEvent = agendaEventStorage.getEventById(eventId);
        DecideTarget target = DecideSteps.targetOf(resolvedEvent == null ? storedEvent : resolvedEvent);
        return decideSteps.<Event, AgendaException, IllegalAccessException> decide(target, () -> {
          Event lockedEvent = agendaEventStorage.getEventById(eventId);
          if (lockedEvent == null) {
            throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
          }
          return writeUpdatedEvent(event, lockedEvent, save, calendar, userIdentityId);
        });
      });
    } catch (ResolveAgainException e) {
      throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
    }
  }

  /**
   * The row an update writes, built from the payload and the event as stored.
   *
   * @param event the event as the caller sent it, its dates adjusted
   * @param storedEvent the event as stored
   * @param calendar the calendar it is saved into
   * @param userIdentityId who is saving
   * @return the row to write, with the open flag and the limit resolved
   */
  private Event toEventToUpdate(Event event, Event storedEvent, Calendar calendar, long userIdentityId) {
    // The participant permissions are the creator's to grant: another editor
    // keeps the stored values. One lowering is let through: opening the event
    // clears the invite permission for whoever may open it, since the two
    // exclude each other and the forms never show that permission — it follows
    // "can modify" through a watcher, and an older one left it on. Without
    // this, an editor who is not the creator could never open such an event
    // through a full save: the stored value would stay and the invariant
    // below would drop the opening without a word. Never a raise: a payload
    // that opens while asking for the permission keeps the stored value.
    boolean creator = storedEvent.getCreatorId() == userIdentityId;
    boolean opening = Boolean.TRUE.equals(event.getOpen());
    boolean allowAttendeeToUpdate = creator ? event.isAllowAttendeeToUpdate() : storedEvent.isAllowAttendeeToUpdate();
    boolean allowAttendeeToInvite = allowAttendeeToUpdate
        || (creator ? event.isAllowAttendeeToInvite()
                    : storedEvent.isAllowAttendeeToInvite() && (!opening || event.isAllowAttendeeToInvite()));

    Event eventToUpdate = new Event(event.getId(),
                                    event.getParentId(),
                                    event.getCalendarId(),
                                    storedEvent.getCreatorId(),
                                    userIdentityId,
                                    storedEvent.getCreated(),
                                    ZonedDateTime.now(),
                                    event.getSummary(),
                                    event.getDescription(),
                                    event.getLocation(),
                                    event.getColor(),
                                    event.getTimeZoneId(),
                                    event.getStart(),
                                    event.getEnd(),
                                    event.isAllDay(),
                                    event.getAvailability(),
                                    event.getVisibility(),
                                    event.getStatus(),
                                    event.getRecurrence(),
                                    event.getOccurrence(),
                                    null,
                                    allowAttendeeToUpdate,
                                    allowAttendeeToInvite);

    // 'open' is not part of the positional constructor above. A payload that
    // does not state it (null) keeps the stored value, so no client can lock or
    // open an event by omission; an explicit value is applied under the same
    // canUpdateEvent right as the rest of the save. The invariant (canBeOpen)
    // is evaluated on the TARGET calendar, the derived status and the two
    // participant permissions as the creator-only rule above resolved them, so
    // moving an event to a personal calendar, turning it into a date poll or
    // allowing its participants to modify it or invite locks it.
    // This is also the path that writes the flag onto one date of a series:
    // since US06 each row carries its own, so the scope the organiser chose in
    // the form is what decides which rows are written, not this method.
    boolean open = event.getOpen() == null ? Boolean.TRUE.equals(storedEvent.getOpen()) : event.getOpen();
    eventToUpdate.setOpen(open && canBeOpen(eventToUpdate, calendar));
    // The limit is not part of the positional constructor above either. Not
    // stated, it keeps the stored one, like the flag; it holds on an event
    // that may have one only, so closing the event removes it (D15) and a
    // reopened event starts with no limit (D6). The reached mark is not
    // written by a save of the row at all
    int capacity = event.getCapacity() == null ? SeatRule.capacityOf(storedEvent) : event.getCapacity();
    eventToUpdate.setCapacity(canHaveCapacity(eventToUpdate, calendar) ? capacity : 0);
    return eventToUpdate;
  }

  private Event writeUpdatedEvent(Event event,
                                  Event storedEvent,
                                  EventSave save,
                                  Calendar calendar,
                                  long userIdentityId) throws AgendaException, IllegalAccessException {
    long eventId = event.getId();
    List<EventAttendee> attendees = save.attendees();
    List<EventConference> conferences = save.conferences();
    List<EventReminder> reminders = save.reminders();
    List<EventDateOption> dateOptions = save.dateOptions();
    RemoteEvent remoteEvent = save.remoteEvent();
    boolean sendInvitation = save.sendInvitation();

    Event eventToUpdate = toEventToUpdate(event, storedEvent, calendar, userIdentityId);
    if (save.decidesCapacity()) {
      // Every refusal comes before the first write
      checkCapacityChange(storedEvent,
                          eventToUpdate,
                          removedIdentityIds(eventId, attendees),
                          save.confirmClose(),
                          calendar,
                          true);
    }
    checkExternalGuests(storedEvent, eventToUpdate, attendees, null);

    AgendaEventModification eventModifications = new AgendaEventModification(eventId, event.getCalendarId(), userIdentityId);
    eventModifications.addModificationType(AgendaEventModificationType.UPDATED);
    // The modification is detected on the incoming event, whose 'open' is what
    // the client asked for (null when it did not ask at all); the audit must
    // report what was written instead, or it would announce a toggle on every
    // partial payload and stay silent when a move actually locked the event.
    // The limit likewise
    event.setOpen(eventToUpdate.getOpen());
    event.setCapacity(eventToUpdate.getCapacity());
    Utils.detectEventModifiedFields(event, storedEvent, eventModifications);
    markDatesOfOccurrence(storedEvent, eventToUpdate, eventModifications.hasModifiedDate());
    Event updatedEvent = agendaEventStorage.updateEvent(eventToUpdate);
    // A limit written clears the mark first, so that an answer this save
    // stores can report the new limit it fills (D7); the mark is written
    // again from the answers once the attendees are saved below
    boolean capacityChanged = SeatRule.capacityOf(storedEvent) != SeatRule.capacityOf(updatedEvent);
    if (capacityChanged && storedEvent.getCapacityReachedDate() != null) {
      agendaEventStorage.saveCapacityReachedDate(eventId, null);
    }

    createOrUpdateEventProperties(event.getParameters(), updatedEvent);
    // Snapshotted before saving, like the attendees below: a date whose
    // conferences are the ones the series had carries inheritance, not intent,
    // and the merge below needs that reference
    List<EventConference> previousConferences = conferenceService.getEventConferences(eventId);
    Set<AgendaEventModificationType> conferenceModifications = conferenceService.saveEventConferences(eventId, conferences);
    eventModifications.addModificationTypes(conferenceModifications);

    Set<AgendaEventModificationType> reminderModifications = reminderService.saveEventReminders(updatedEvent,
                                                                                                reminders,
                                                                                                userIdentityId);
    eventModifications.addModificationTypes(reminderModifications);

    remoteEventService.saveRemoteEvent(eventId, remoteEvent, userIdentityId);

    boolean resetResponses =
                           (updatedEvent.getStatus() == EventStatus.TENTATIVE || storedEvent.getStatus() == EventStatus.TENTATIVE)
                               && updatedEvent.getStatus() != storedEvent.getStatus();
    // Snapshotted before saving, because saving removes the rows of attendees
    // dropped from the event: a listener reading the attendees afterwards would
    // never see the users the invitation just disappeared for
    List<EventAttendee> previousAttendees = attendeeService.getEventAttendees(eventId).getEventAttendees();
    if (eventModifications.hasModifiedDate()) {
      eventModifications.setFormerAcceptedIdentityIds(acceptedIdentityIds(previousAttendees));
    }
    Set<AgendaEventModificationType> attendeeModifications = attendeeService.saveEventAttendees(updatedEvent,
                                                                                                attendees,
                                                                                                userIdentityId,
                                                                                                sendInvitation,
                                                                                                resetResponses,
                                                                                                eventModifications);
    eventModifications.addModificationTypes(attendeeModifications);

    // A change on the series reaches the dates that were individually modified
    // instead of deleting them. Run here, after the
    // series and its attendee list are stored, for three reasons: an until is a
    // LocalDate that does not round-trip across zones, so the stored recurrence
    // is the one every later read expands; a series update that fails leaves
    // its occurrences untouched; and the new attendee list of the series is
    // what those dates must be carried towards.
    if (updatedEvent.getParentId() <= 0
        && (updatedEvent.getRecurrence() != null || storedEvent.getRecurrence() != null)) {
      applySeriesChangeToExceptionalOccurrences(storedEvent,
                                                updatedEvent,
                                                previousAttendees,
                                                previousConferences,
                                                userIdentityId);
    }
    // The waiting lists this limit gives seats to were promoted by the attendee
    // save above, after the ones the save removes, and on the dates a series
    // stores by the merge above: the reached mark is written now, from the
    // answers the row holds, a series' from the dates it reports (D7). A
    // stored date the save brings, full, among the dates its series reports
    // marks the series silently
    if (capacityChanged) {
      writeCapacityReachedDate(eventId);
    }
    markSeriesReachedByDateJoined(storedEvent, updatedEvent);

    if (eventModifications.hasModification(AgendaEventModificationType.START_DATE_UPDATED)) {
      List<EventReminder> allReminders = reminderService.getEventReminders(eventId);
      reminderService.saveEventReminders(updatedEvent, allReminders);
    }

    if (dateOptions != null && !dateOptions.isEmpty()) {
      Set<AgendaEventModificationType> dateOptionModifications = datePollService.updateEventDateOptions(eventId, dateOptions);
      eventModifications.addModificationTypes(dateOptionModifications);
      eventModifications.removeModification(AgendaEventModificationType.START_DATE_UPDATED);
      eventModifications.removeModification(AgendaEventModificationType.END_DATE_UPDATED);
    }

    // Carries the attendees before and after the change, so that a listener
    // reaches both those the update invited and those it removed
    List<EventAttendee> concernedAttendees = new ArrayList<>(previousAttendees);
    List<EventAttendee> savedAttendees = attendeeService.getEventAttendees(eventId).getEventAttendees();
    concernedAttendees.addAll(savedAttendees);
    eventModifications.setRemovedIdentityIds(leftOut(previousAttendees, savedAttendees));
    Utils.broadcastEvent(listenerService,
                         Utils.POST_UPDATE_AGENDA_EVENT_EVENT,
                         eventModifications,
                         new EventAttendeeList(concernedAttendees));
    notifyOwnerOfEditorChange(updatedEvent,
                              userIdentityId,
                              CalendarEditorChangeKind.CHANGED,
                              writeRightOf(updatedEvent, userIdentityId));

    return updatedEvent;
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public void updateEventFields(long eventId,
                                Map<String, List<String>> fields,
                                boolean updateAllOccurrences,
                                boolean sendInvitations,
                                boolean confirmClose,
                                long userIdentityId) throws IllegalAccessException, ObjectNotFoundException, AgendaException {
    if (userIdentityId <= 0) {
      throw new IllegalArgumentException("userIdentityId is mandatory");
    }
    if (fields == null || fields.isEmpty()) {
      throw new IllegalArgumentException("fields is mandatory");
    }
    if (eventId <= 0) {
      throw new IllegalArgumentException("Event id must not be null");
    }
    Event event = getEventById(eventId);
    if (event == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
    }

    Identity userIdentity = identityManager.getIdentity(String.valueOf(userIdentityId));
    if (userIdentity == null) {
      throw new IllegalAccessException("User '" + userIdentityId + "' doesn't exist");
    }

    if (!canUpdateEvent(event, userIdentityId)) {
      throw new IllegalAccessException("User '" + userIdentityId + "' can't update event " + eventId);
    }

    FieldsPatch patch = new FieldsPatch(fields, updateAllOccurrences, sendInvitations, confirmClose);
    if (!holdsCapacityState(event) && !fields.containsKey(CAPACITY_FIELD)
        && !(updateAllOccurrences && datesHoldCapacityState(event))) {
      writeEventFields(event, patch, false, userIdentityId);
      return;
    }
    // Decided like a full save of such an event, on the rows as locked
    try {
      decideSteps.<Void, AgendaException, IllegalAccessException> resolvingAgainOnce(() -> {
        Event resolvedEvent = agendaEventStorage.getEventById(eventId);
        DecideTarget target = DecideSteps.targetOf(resolvedEvent == null ? event : resolvedEvent);
        return decideSteps.<Void, AgendaException, IllegalAccessException> decide(target, () -> {
          Event lockedEvent = agendaEventStorage.getEventById(eventId);
          if (lockedEvent == null) {
            throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
          }
          writeEventFields(lockedEvent, patch, true, userIdentityId);
          return null;
        });
      });
    } catch (ResolveAgainException e) {
      throw new AgendaException(AgendaExceptionType.EVENT_NOT_FOUND);
    }
  }

  private void writeEventFields(Event event,
                                FieldsPatch patch,
                                boolean decidesCapacity,
                                long userIdentityId) throws AgendaException, IllegalAccessException {
    long eventId = event.getId();
    Map<String, List<String>> fields = patch.fields();
    boolean updateAllOccurrences = patch.updateAllOccurrences();
    Event originalEvent = event.clone();

    // The zone comes first: a time given without an offset is read in it
    List<Entry<String, List<String>>> fieldsEntries = new ArrayList<>(fields.entrySet());
    fieldsEntries.sort(Comparator.comparing(entry -> !"timeZoneId".equals(entry.getKey())));
    for (Entry<String, List<String>> entry : fieldsEntries) {
      String fieldName = entry.getKey();
      String fieldValue = null;
      List<String> fieldValues = entry.getValue();
      if (fieldValues != null) {
        if (fieldValues.size() > 1) {
          throw new AgendaException(AgendaExceptionType.EVENT_FIELD_VALUE_NOT_MULTIVALUED);
        } else if (!fieldValues.isEmpty()) {
          fieldValue = fieldValues.get(0);
        }
      }
      updateEventField(event, fieldName, fieldValue, userIdentityId);
    }

    if (event.getStart().isAfter(event.getEnd())) {
      throw new AgendaException(AgendaExceptionType.EVENT_START_DATE_BEFORE_END_DATE);
    }

    // Both checks below are evaluated after the field loop, on the calendar the
    // event lands in, so that a patch moving it and changing something else at
    // once is judged where it ends up rather than where it started.
    Calendar targetCalendar = agendaCalendarService.getCalendarById(event.getCalendarId());

    // Moving the event to another calendar additionally requires the right to
    // create events in the TARGET calendar, exactly as the full-save path
    // requires it: being allowed to update an event must not grant filing it
    // into someone else's calendar — and canUpdateEvent above is satisfied by a
    // mere attendee when allowAttendeeToUpdate is set
    if (originalEvent.getCalendarId() != event.getCalendarId() && !canCreateEvent(targetCalendar, userIdentityId)) {
      throw new IllegalAccessException("User '" + userIdentityId + "' can't move event " + eventId + " to calendar "
          + event.getCalendarId());
    }

    // The open invariant excludes the two participant permissions, in both
    // directions. A patch that allows the participants to modify the event or
    // to invite while it stays open is a deliberate act, refused with its own
    // code: the form never sends it, each option being disabled while the other
    // is on, and the full-save path resolves the same conflict by locking.
    boolean openAfterPatch = Boolean.TRUE.equals(event.getOpen());
    if (openAfterPatch
        && !fields.containsKey("open")
        && (fields.containsKey("allowAttendeeToUpdate") || fields.containsKey("allowAttendeeToInvite"))
        && (event.isAllowAttendeeToUpdate() || event.isAllowAttendeeToInvite())) {
      throw new IllegalArgumentException("agenda.openEvent.attendeePermissionNotAllowed");
    }
    // What happens when the open invariant fails depends on who asked: a patch
    // that carries 'open' is a deliberate act and is refused, while a patch that
    // merely moves an already open event into a personal calendar, or turns it
    // into a date poll, locks it silently — the same outcome the full-save path
    // gives that operation.
    if (openAfterPatch && !canBeOpen(event, targetCalendar)) {
      if (fields.containsKey("open")) {
        throw new IllegalArgumentException("agenda.openEvent.notAllowed");
      }
      event.setOpen(false);
    }
    // An open event never holds a person from outside the platform: a patch
    // that opens one that does is refused. Opened with all its dates, a series
    // leaves closed a date holding one of its own (mergeOpenAndCapacity)
    if (Boolean.TRUE.equals(event.getOpen()) && !Boolean.TRUE.equals(originalEvent.getOpen())
        && Utils.holdsExternalGuest(identityManager, attendeeService.getEventAttendees(eventId).getEventAttendees())) {
      throw new IllegalArgumentException(Utils.EXTERNAL_GUESTS_INVITED);
    }
    // The limit holds on an event that may have one only: a patch that asks
    // for one on any other is refused, and one that closes the event removes
    // it (D15)
    if (!canHaveCapacity(event, targetCalendar)) {
      if (fields.containsKey(CAPACITY_FIELD)) {
        throw new IllegalArgumentException(CAPACITY_NOT_ALLOWED);
      }
      event.setCapacity(0);
    }
    if (decidesCapacity) {
      // No attendee list travels on this path: nobody is removed
      checkCapacityChange(originalEvent,
                          event,
                          Collections.emptySet(),
                          patch.confirmClose(),
                          targetCalendar,
                          updateAllOccurrences);
    }

    event.setModifierId(userIdentityId);
    AgendaEventModification eventModifications = new AgendaEventModification(eventId, event.getCalendarId(), userIdentityId);
    eventModifications.addModificationType(AgendaEventModificationType.UPDATED);
    Utils.detectEventModifiedFields(event, originalEvent, eventModifications);
    if (eventModifications.hasModifiedDate()) {
      eventModifications.setFormerAcceptedIdentityIds(acceptedIdentityIds(attendeeService.getEventAttendees(eventId)
                                                                                         .getEventAttendees()));
    }
    markDatesOfOccurrence(originalEvent, event, eventModifications.hasModifiedDate());
    event = agendaEventStorage.updateEvent(event);
    boolean reachesTheStoredDates = updateAllOccurrences && event.getParentId() <= 0 && event.getRecurrence() != null;
    if (reachesTheStoredDates) {
      // The series' reached mark is written below, once the dates it stores
      // have decided their seats under the limit
      promoteOnCapacityChange(originalEvent, event);
    } else {
      applyCapacityChange(originalEvent, event);
      markSeriesReachedByDateJoined(originalEvent, event);
    }
    // A switch to a date poll starts every answer over but the modifier's, the
    // waiting list included, in the step that switches it, atomic with the
    // limit it removes (D19): nobody is promoted, and the listener of the
    // update finds nothing left to reset. A poll, never open nor limited, and
    // an event that holds no capacity state leave the reset to that listener.
    if (decidesCapacity && becomesDatePoll(originalEvent, event)) {
      resetResponses(eventId, Collections.singleton(userIdentityId));
    }

    // A patch meant for the whole series reaches the dates individually
    // modified instead of deleting them, and leaves the properties customised
    // there untouched. Run on the stored event for the same reasons as the
    // full-save path.
    if (reachesTheStoredDates) {
      // No attendee list travels on this path: a patch changes fields, never
      // the people invited
      applySeriesChangeToExceptionalOccurrences(originalEvent, event, null, null, userIdentityId);
      if (SeatRule.capacityOf(originalEvent) != SeatRule.capacityOf(event)) {
        writeCapacityReachedDate(eventId);
      }
    }

    if (fields.containsKey("start")) {
      List<EventReminder> reminders = reminderService.getEventReminders(event.getId());
      reminderService.saveEventReminders(event, reminders);
    }

    if (patch.sendInvitations()) {
      List<EventAttendee> eventAttendees = attendeeService.getEventAttendees(eventId).getEventAttendees();
      attendeeService.sendInvitations(event, eventAttendees, eventModifications);
    }

    Utils.broadcastEvent(listenerService, Utils.POST_UPDATE_AGENDA_EVENT_EVENT, eventModifications, null);
    notifyOwnerOfEditorChange(event, userIdentityId, CalendarEditorChangeKind.CHANGED, writeRightOf(event, userIdentityId));
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public Event deleteEventById(long eventId, long userIdentityId) throws IllegalAccessException, ObjectNotFoundException {
    if (userIdentityId <= 0) {
      throw new IllegalArgumentException("userIdentityId is mandatory");
    }
    if (eventId <= 0) {
      throw new IllegalArgumentException("eventId must be positive");
    }
    Event event = agendaEventStorage.getEventById(eventId);
    if (event == null) {
      throw new ObjectNotFoundException("Event with id " + eventId + " is not found");
    }
    if (!canUpdateEvent(event, userIdentityId)) {
      throw new IllegalAccessException("User " + userIdentityId + " hasn't enough privileges to delete event with id " + eventId);
    }
    EventAttendeeList eventAttendeeList = attendeeService.getEventAttendees(event.getId());
    // Read while the event and its attendee rows are still there: after the
    // deletion an attendee allowed to update would read as a share editor
    EventWriteRight right = writeRightOf(event, userIdentityId);

    agendaEventStorage.deleteEventById(eventId);

    event.setModifierId(userIdentityId);

    AgendaEventModification eventModifications = new AgendaEventModification(eventId, event.getCalendarId(), userIdentityId);
    eventModifications.addModificationType(AgendaEventModificationType.DELETED);
    eventModifications.setFormerEvent(event);
    attendeeService.sendInvitations(event, eventAttendeeList.getEventAttendees(), eventModifications);
    // Carries the attendees snapshotted above: the rows are deleted along with
    // the event, so a listener that needs to reach them can no longer look them
    // up by event id
    Utils.broadcastEvent(listenerService, Utils.POST_DELETE_AGENDA_EVENT_EVENT, eventModifications, eventAttendeeList);
    notifyOwnerOfEditorChange(event, userIdentityId, CalendarEditorChangeKind.REMOVED, right);
    return event;
  }

  /**
   * Replaces how the calendars of an owner's subscriptions are looked up, for
   * tests: the default resolves the subscription service from the container on
   * first use.
   *
   * @param calendarSubscriptionAccess the lookup
   */
  public void setCalendarSubscriptionAccess(CalendarSubscriptionAccess calendarSubscriptionAccess) {
    this.calendarSubscriptionAccess = calendarSubscriptionAccess;
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public List<Event> getEvents(EventFilter eventFilter,
                               ZoneId userTimeZone,
                               long userIdentityId) throws IllegalAccessException {
    return getEvents(eventFilter, userTimeZone, userIdentityId, new HashMap<>());
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public List<Event> getEvents(EventFilter eventFilter,
                               ZoneId userTimeZone,
                               long userIdentityId,
                               Map<Long, EventAttendeeList> attendeesByEventId) throws IllegalAccessException {
    if (eventFilter == null) {
      throw new IllegalArgumentException("eventFilter is mandatory");
    }

    Identity userIdentity = identityManager.getIdentity(String.valueOf(userIdentityId));
    if (userIdentity == null) {
      throw new IllegalAccessException("User with name " + userIdentityId + " doesn't exist");
    }

    List<Long> ownerIds = eventFilter.getOwnerIds();
    if (ownerIds != null) {
      for (Long ownerId : ownerIds) {
        if (!Utils.canAccessCalendar(identityManager, spaceService, ownerId, userIdentityId)) {
          throw new IllegalAccessException("User '" + userIdentity.getId() + "' is not allowed to access calendar of identity '"
              + ownerIds + "'");
        }
      }
    }

    // The calendars other users shared with the reader (EXO-90357): named by
    // the client — each name checked against the reader, since an unchecked
    // id would read any calendar — or, when the client names none and asks
    // for no particular owner, every calendar shared with them
    List<Long> calendarIds = sharedCalendarIdsToRead(eventFilter, userIdentityId);

    long attendeeId = eventFilter.getAttendeeId();
    if (attendeeId > 0) {
      if (!String.valueOf(attendeeId).contentEquals(userIdentity.getId())) {
        throw new IllegalAccessException("User '" + userIdentity.getId() + "' is not allowed to access calendar of identity '"
            + attendeeId + "'");
      }
      List<Long> attendeeSpaceIds = Utils.getCalendarOwnersOfUser(spaceService, identityManager, userIdentity);
      eventFilter.setAttendeeWithSpacesIds(attendeeSpaceIds);
      // The events a calendar subscription imported are nobody's invitation
      // (EXO-90373): a subscribed calendar is a read-only copy of someone
      // else's calendar, so a space's import writes no attendee row, and an
      // attendee-keyed listing — the personal agenda's default view — would
      // hide them. They belong to their owner, so the subscribed calendars of
      // the owners this listing reads are added to it, whatever the attendee
      // criteria say. Those owners are the ones the reader was already allowed
      // for, checked above, so nothing new is read: unticking the space in the
      // left panel takes its owner out, and its subscribed events with it.
      //
      // Only when the caller asks for them: the attendee and response
      // criteria do not apply to these calendars, so a caller that did not ask
      // - a reader computing when somebody is busy, a seeding of "the meetings
      // they attend", a listing of one attendee response - would get every
      // imported occurrence as if it were theirs
      // (EventFilter.subscribedCalendarsIncluded).
      if (eventFilter.isSubscribedCalendarsIncluded()) {
        List<Long> readOwners = ownerIds == null ? attendeeSpaceIds : ownerIds;
        List<Long> subscribed = calendarSubscriptionAccess.getSubscriptionCalendarIds(readOwners);
        if (!subscribed.isEmpty()) {
          calendarIds = Stream.concat(calendarIds.stream(), subscribed.stream()).distinct().toList();
        }
      }
    } else if (ownerIds == null) {
      // If no attendee is selected, and no owners, filter events by use
      // spaceIds
      ownerIds = Utils.getCalendarOwnersOfUser(spaceService, identityManager, userIdentity);
    }

    // Retrieve events minus a day and plus a day to include all day events
    // That could transit due to timezone of user. Then filter resulted events
    // at the end to get only events that are between orginal start and end
    // dates. Example: given:
    // - an all day event of 2020-09-02 is stored in UTC in DB with information
    // (start = 2020-09-02T00:00:00Z, end = 2020-09-02T23:59:59Z )
    // - the user has a timezone +03:00
    // - the search is made on events between 2020-09-02T00:00:00+03:00, end =
    // 2020-09-02T02:00:00+03:00
    // The event isn't retrieved with the query dates because in DB, the start
    // and end dates are different, using user timezone (start =
    // 2020-09-02T03:00:00+03:00, end = 2020-09-03T02:59:59+03:00 ). Thus the
    // event will not be retrieved
    ZonedDateTime start = eventFilter.getStart();
    ZonedDateTime end = eventFilter.getEnd();
    ZonedDateTime startMinusADay = start.minusDays(1);
    ZonedDateTime endPlusADay = end == null ? null : end.plusDays(1);
    int limit = eventFilter.getLimit();
    if (limit > 0) {
      EventFilter maxEndDateFilter = eventFilter.clone();
      maxEndDateFilter.setOwnerIds(ownerIds);
      maxEndDateFilter.setCalendarIds(calendarIds);
      maxEndDateFilter.setStart(startMinusADay);
      maxEndDateFilter.setEnd(endPlusADay);
      ZonedDateTime maxEndDate = getMaxEndDate(maxEndDateFilter, userTimeZone);
      if (maxEndDate == null) {
        return Collections.emptyList();
      }
      endPlusADay = maxEndDate.plusDays(1);
    }

    EventFilter requestEventFilter = eventFilter.clone();
    requestEventFilter.setOwnerIds(ownerIds);
    requestEventFilter.setCalendarIds(calendarIds);
    requestEventFilter.setStart(startMinusADay);
    requestEventFilter.setEnd(endPlusADay);
    List<Long> eventIds = this.agendaEventStorage.getEventIds(requestEventFilter);
    return computeEventsProperties(eventIds,
                                   start,
                                   end,
                                   userTimeZone,
                                   false,
                                   limit,
                                   userIdentity,
                                   startMinusADay,
                                   endPlusADay,
                                   attendeesByEventId);
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public List<Event> getParentRecurrentEvents(ZonedDateTime start, ZonedDateTime end, ZoneId timeZone) {
    List<Event> events = this.agendaEventStorage.getParentRecurrentEventIds(start, end);
    events.forEach(event -> adjustEventDatesForRead(event, timeZone));
    return events;
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public boolean canAccessEvent(Event event, long identityId) {
    return getEventAccess(event, identityId) != EventAccess.NONE;
  }

  /**
   * {@inheritDoc}
   * <p>
   * The reading that existed before sharing — the reader may see the calendar,
   * or is invited — is {@link EventAccess#FULL}; a reader admitted only by a
   * share record (EXO-90357) is {@link EventAccess#SHARED} when the share is
   * for viewing and {@link EventAccess#SHARED_EDIT} when it is for editing
   * (EXO-90378), and only a user can be either: a share names a user, never a
   * space or a guest. The share is asked last, so nobody who could read before
   * is ever read as a sharee, and it is asked <b>once</b> — the level comes
   * back with the answer, from the reader's own cached map.
   */
  @Override
  public EventAccess getEventAccess(Event event, long identityId) {
    return getEventAccess(event, identityId, eventId -> attendeeService.isEventAttendee(eventId, identityId));
  }

  /**
   * {@link #getEventAccess(Event, long)}, with the invitee decision given by
   * the caller.
   *
   * @param event the event, as stored
   * @param identityId {@link Identity} identifier of the reader
   * @param isInvitee whether the reader is invited to an event, by its id
   * @return the access of the reader to the event
   */
  private EventAccess getEventAccess(Event event, long identityId, LongPredicate isInvitee) {
    long calendarId = event.getCalendarId();
    Calendar calendar = agendaCalendarService.getCalendarById(calendarId);
    if (calendar == null || calendar.isDeleted()) {
      return EventAccess.NONE;
    }

    Identity identity = identityManager.getIdentity(String.valueOf(identityId));
    if (identity == null) {
      return EventAccess.NONE;
    }
    boolean user = StringUtils.equals(OrganizationIdentityProvider.NAME, identity.getProviderId());
    // The calendar half is the one the answer right of an open event reuses
    // (AgendaEventAttendeeService#canRespondToEvent): one rule, written once
    if (Utils.canAccessEventCalendar(identityManager, spaceService, calendar, identityId)) {
      return EventAccess.FULL;
    }
    if (isInvitee.test(getEventIdOrParentId(event))) {
      return EventAccess.FULL;
    }
    if (user) {
      CalendarShareLevel level = calendarShareAccess.levelOf(calendarId, identityId);
      if (level != null) {
        return accessOf(level);
      }
    }
    return EventAccess.NONE;
  }

  /**
   * How a share of a given level is read (EXO-90378). The one place the two
   * vocabularies meet, so a level added later has a single line to answer for
   * rather than a condition repeated across the read paths.
   *
   * @param level the level of the share, never null here
   * @return {@link EventAccess#SHARED_EDIT} for an edit share,
   *         {@link EventAccess#SHARED} otherwise
   */
  private static EventAccess accessOf(CalendarShareLevel level) {
    return level == CalendarShareLevel.EDIT ? EventAccess.SHARED_EDIT : EventAccess.SHARED;
  }

  /**
   * Renders an event for the access its reader has, through the one helper
   * every read path goes through, {@link Utils#maskForAccess(Event, EventAccess)}:
   * the access is stamped on the event, and a private event read through a
   * share alone becomes busy time (EXO-90357).
   *
   * @param event the event, a copy of the cached one
   * @param access how the reader may read it
   * @return the same event, masked when it must be
   */
  static Event maskForAccess(Event event, EventAccess access) {
    return Utils.maskForAccess(event, access);
  }

  /**
   * The shared calendars a listing reads (EXO-90357): the ones the client
   * names, each checked against the reader, or — when it names none and
   * restricts no owner — every calendar shared with the reader.
   *
   * @param eventFilter the filter as the client sent it
   * @param userIdentityId identity identifier of the reader
   * @return the calendar identifiers to read on top of the owner criteria,
   *         empty for none
   * @throws IllegalAccessException when a named calendar is neither
   *           accessible to the reader nor shared with them
   */
  private List<Long> sharedCalendarIdsToRead(EventFilter eventFilter, long userIdentityId) throws IllegalAccessException {
    List<Long> named = eventFilter.getCalendarIds();
    if (named == null) {
      return CollectionUtils.isEmpty(eventFilter.getOwnerIds()) ? calendarShareAccess.getSharedCalendarIds(userIdentityId)
                                                                : Collections.emptyList();
    }
    List<Long> shared = null;
    for (Long calendarId : named) {
      Calendar calendar = calendarId == null || calendarId <= 0 ? null : agendaCalendarService.getCalendarById(calendarId);
      if (calendar == null || calendar.isDeleted()) {
        throw new IllegalAccessException("User '" + userIdentityId + "' is not allowed to access calendar '" + calendarId + "'");
      }
      if (Utils.canAccessCalendar(identityManager, spaceService, calendar.getOwnerId(), userIdentityId)) {
        continue;
      }
      if (shared == null) {
        shared = calendarShareAccess.getSharedCalendarIds(userIdentityId);
      }
      if (!shared.contains(calendarId)) {
        throw new IllegalAccessException("User '" + userIdentityId + "' is not allowed to access calendar '" + calendarId + "'");
      }
    }
    return new ArrayList<>(named);
  }


  /**
   * Tells the calendar's owner that a colleague they shared it with for
   * editing wrote in it (EXO-90378), and tells them nothing otherwise.
   * <p>
   * The decision lives here, in the service, because it is the one place that
   * knows by what right the writer wrote: {@link EventWriteRight#SHARE_EDITOR}
   * and nothing else. A change by the owner, by a space manager, by the
   * event's creator or by an attendee allowed to update raises nothing — the
   * owner is told about the one case they cannot otherwise see coming.
   * <p>
   * Everything the notification needs is captured now, the summary included: a
   * deletion leaves no event to read afterwards, and the three kinds must read
   * alike. A failure to broadcast is never a failure to write.
   *
   * @param event the event, as it stood when the change was made
   * @param userIdentityId {@link Identity} identifier of the writer
   * @param kind what they did
   * @param right the right they wrote by, taken <b>before</b> the write where
   *          the write removes what the right is read from — a deletion takes
   *          the attendee rows with it, and an attendee allowed to update
   *          would read as a share editor afterwards
   */
  private void notifyOwnerOfEditorChange(Event event,
                                         long userIdentityId,
                                         CalendarEditorChangeKind kind,
                                         EventWriteRight right) {
    if (event == null || right != EventWriteRight.SHARE_EDITOR) {
      return;
    }
    Calendar calendar = agendaCalendarService.getCalendarById(event.getCalendarId());
    if (calendar == null || calendar.isDeleted() || calendar.getOwnerId() == userIdentityId) {
      return;
    }
    CalendarEditorChange change = new CalendarEditorChange(calendar.getId(),
                                                           calendar.getOwnerId(),
                                                           userIdentityId,
                                                           event.getId(),
                                                           StringUtils.defaultString(event.getSummary()),
                                                           kind);
    Utils.broadcastEvent(listenerService, CALENDAR_EDITED_BY_SHAREE_EVENT, change, calendar.getOwnerId());
  }

  /**
   * By what right a user may write an event, {@link EventWriteRight#NONE} for
   * none.
   *
   * @param event the event, as stored
   * @param userIdentityId {@link Identity} identifier of the user
   * @return the right, never null
   */
  private EventWriteRight writeRightOf(Event event, long userIdentityId) {
    return writeRightOf(event, userIdentityId, eventId -> attendeeService.isEventAttendee(eventId, userIdentityId));
  }

  /**
   * {@link #writeRightOf(Event, long)}, with the invitee decision given by the
   * caller.
   *
   * @param event the event, as stored
   * @param userIdentityId {@link Identity} identifier of the user
   * @param isInvitee whether the user attends the event of an identifier
   * @return the right, never null
   */
  private EventWriteRight writeRightOf(Event event, long userIdentityId, LongPredicate isInvitee) {
    // The calendar is read first, and always: an event of a subscribed calendar
    // (EXO-90278) is the feed's, and neither its creator nor its owner updates,
    // moves or deletes it. The read is served by the calendar cache.
    Calendar calendar = agendaCalendarService.getCalendarById(event.getCalendarId());
    if (calendar == null || calendar.isDeleted() || calendar.isSubscription()) {
      return EventWriteRight.NONE;
    }
    if (userIdentityId == event.getCreatorId()
        && Utils.canAccessCalendar(identityManager, spaceService, calendar.getOwnerId(), userIdentityId)) {
      // A creator who can still access the calendar
      return EventWriteRight.CREATOR;
    }
    if (event.isAllowAttendeeToUpdate()
        && isInvitee.test(getEventIdOrParentId(event))) {
      return EventWriteRight.ATTENDEE;
    }
    if (Utils.canEditCalendar(identityManager, spaceService, calendar.getOwnerId(), userIdentityId)) {
      return EventWriteRight.CALENDAR;
    }
    return isSharedForEdit(calendar, userIdentityId) ? EventWriteRight.SHARE_EDITOR : EventWriteRight.NONE;
  }

  /**
   * The permissions a user holds on an event, answered from a single reading
   * of their write right: only an attendee's right costs one more calendar
   * check, for the move right.
   *
   * @param event the event, as stored
   * @param userIdentityId {@link Identity} identifier of the user
   * @param isEventAttendee whether the user attends the event
   * @return the permissions, never null
   */
  private EventPermission permissionOf(Event event, long userIdentityId, boolean isEventAttendee) {
    return permissionOf(event,
                        userIdentityId,
                        isEventAttendee,
                        eventId -> attendeeService.isEventAttendee(eventId, userIdentityId));
  }

  /**
   * {@link #permissionOf(Event, long, boolean)}, with the invitee decision
   * given by the caller.
   *
   * @param event the event, as stored
   * @param userIdentityId {@link Identity} identifier of the user
   * @param isEventAttendee whether the user attends the event
   * @param isInvitee whether the user attends the event of an identifier
   * @return the permissions, never null
   */
  private EventPermission permissionOf(Event event,
                                       long userIdentityId,
                                       boolean isEventAttendee,
                                       LongPredicate isInvitee) {
    EventWriteRight writeRight = writeRightOf(event, userIdentityId, isInvitee);
    return new EventPermission(writeRight != EventWriteRight.NONE,
                               isEventAttendee,
                               canMoveWith(writeRight, event, userIdentityId, isInvitee));
  }

  /**
   * Whether a write right lets its holder move the event into another calendar
   * (EXO-90149): the creator and whoever manages the event's calendar may, an
   * attendee allowed to update the event and a share editor may not.
   * {@link #writeRightOf} answers the attendee right before the calendar one,
   * so an attendee is asked again whether they also manage the calendar.
   * <p>
   * An exceptional occurrence is answered on its series, never on itself. An
   * attendee allowed to update a series may amend one of its dates in place,
   * and storing that amendment makes them the occurrence's creator; read off
   * the occurrence the right would then be {@link EventWriteRight#CREATOR},
   * which is the move right the series denies them — enough to take that date
   * out of the space for every member who reads it. The series is what
   * {@link #checkCanCreateEvent} already asks about for the same reason, and
   * the occurrence carrying its series' right is also what keeps the move
   * available to the series' creator, who is not the creator of a date
   * somebody else amended.
   *
   * @param writeRight the user's right, as {@link #writeRightOf} answered it
   * @param event the event, as stored
   * @param userIdentityId {@link Identity} identifier of the user
   * @return true when the user may move the event
   */
  private boolean canMoveWith(EventWriteRight writeRight, Event event, long userIdentityId) {
    return canMoveWith(writeRight,
                       event,
                       userIdentityId,
                       eventId -> attendeeService.isEventAttendee(eventId, userIdentityId));
  }

  /**
   * {@link #canMoveWith(EventWriteRight, Event, long)}, with the invitee
   * decision given by the caller.
   *
   * @param writeRight the user's right, as {@link #writeRightOf} answered it
   * @param event the event, as stored
   * @param userIdentityId {@link Identity} identifier of the user
   * @param isInvitee whether the user attends the event of an identifier
   * @return true when the user may move the event
   */
  private boolean canMoveWith(EventWriteRight writeRight, Event event, long userIdentityId, LongPredicate isInvitee) {
    Event moveSubject = event;
    EventWriteRight moveRight = writeRight;
    if (event.getParentId() > 0) {
      // The read is served by the event cache, and computeEventsAcl asks once
      // per series, so a listing pays it once however many dates it carries
      Event series = agendaEventStorage.getEventById(event.getParentId());
      if (series != null) {
        moveSubject = series;
        moveRight = writeRightOf(series, userIdentityId, isInvitee);
      }
    }
    if (moveRight == EventWriteRight.CREATOR || moveRight == EventWriteRight.CALENDAR) {
      return true;
    }
    if (moveRight != EventWriteRight.ATTENDEE) {
      return false;
    }
    Calendar calendar = agendaCalendarService.getCalendarById(moveSubject.getCalendarId());
    return calendar != null && Utils.canEditCalendar(identityManager, spaceService, calendar.getOwnerId(), userIdentityId);
  }

  /**
   * Whether a calendar is one user's personal calendar that its owner shared
   * with another user for editing (EXO-90378).
   * <p>
   * Personal calendars only, as EXO-90357: a space calendar is read by its
   * members and written by its redactors and managers, and is not shareable.
   * Users only on both ends: a share names a user, never a space, never a
   * guest. The level comes from {@link CalendarShareAccess}, which answers no
   * level — never the narrower one — when the share service cannot be reached,
   * so an unreachable share service admits no editor.
   *
   * @param calendarId the calendar's identifier; a missing, deleted or
   *          subscribed calendar is shared with nobody
   * @param userIdentityId {@link Identity} identifier of the user
   * @return true when the user holds an edit share on it
   */
  private boolean isSharedForEdit(long calendarId, long userIdentityId) {
    Calendar calendar = agendaCalendarService.getCalendarById(calendarId);
    return calendar != null && !calendar.isDeleted() && !calendar.isSubscription() && isSharedForEdit(calendar, userIdentityId);
  }

  /**
   * Whether a calendar is one user's personal calendar that its owner shared
   * with another user for editing (EXO-90378), the calendar already read.
   *
   * @param calendar the calendar, already known to exist and not to be a
   *          subscription
   * @param userIdentityId {@link Identity} identifier of the user
   * @return true when the user holds an edit share on it
   */
  private boolean isSharedForEdit(Calendar calendar, long userIdentityId) {
    if (!calendarShareAccess.isSharedForEditWith(calendar.getId(), userIdentityId)) {
      return false;
    }
    Identity owner = identityManager.getIdentity(String.valueOf(calendar.getOwnerId()));
    if (owner == null || !owner.isUser()) {
      return false;
    }
    Identity user = identityManager.getIdentity(String.valueOf(userIdentityId));
    return user != null && user.isUser();
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public boolean canUpdateEvent(Event event, long userIdentityId) {
    return writeRightOf(event, userIdentityId) != EventWriteRight.NONE;
  }

  /**
   * {@inheritDoc} Never in a subscribed calendar (EXO-90278), whose events come
   * from its feed alone. A colleague holding an edit share on a personal
   * calendar creates in it as its owner would (EXO-90378).
   */
  @Override
  public boolean canCreateEvent(Calendar calendar, long userIdentityId) {
    if (calendar.isSubscription()) {
      return false;
    }
    return Utils.canCreateEvent(identityManager, spaceService, calendar.getOwnerId(), userIdentityId)
        || isSharedForEdit(calendar, userIdentityId);
  }

  /**
   * Where the open flag may be true at all, whatever the client sends: an event
   * that is not a date poll (opening a date poll is out of scope), in a space
   * calendar (in a personal calendar nobody but the owner and the invitees can
   * reach the event, so there is nobody to open it to), and whose participants
   * are allowed neither to modify it nor to invite. Answering an open event
   * writes a full attendee row, and either permission would hand the edit,
   * delete or invite right to whoever clicks Yes, Maybe or No on an event they
   * were not invited to: opening widens the right to answer and nothing else,
   * so the flag and the two permissions are mutually exclusive. The server-side
   * invariant behind the board's rules, independent of the UI hiding or
   * disabling the padlock.
   * <p>
   * One occurrence of a series may carry its own value: the rule does not
   * refuse an event that has a parent, since a change on the series merges
   * into the dates individually modified instead of deleting them, so a value
   * written on an occurrence row survives the next save of its series.
   *
   * @param eventToStore the event as the save is about to store it: its status
   *          as derived from the date options, its participant permissions as
   *          resolved for this save
   * @param calendar the calendar the event is saved into
   * @return whether the open flag may be stored as true
   */
  private boolean canBeOpen(Event eventToStore, Calendar calendar) {
    return eventToStore.getStatus() != EventStatus.TENTATIVE
        && isSpaceCalendar(calendar)
        && !eventToStore.isAllowAttendeeToUpdate()
        && !eventToStore.isAllowAttendeeToInvite();
  }

  /**
   * In a personal calendar nobody but the owner and the invitees can reach the
   * event, so there is nobody to open it to.
   */
  private boolean isSpaceCalendar(Calendar calendar) {
    Identity owner = calendar == null ? null : identityManager.getIdentity(String.valueOf(calendar.getOwnerId()));
    return owner != null && owner.isSpace();
  }

  /**
   * Whether an event may hold a capacity limit: an open event, the open
   * invariant holding, a series and a date of it alike (D5).
   *
   * @param eventToStore the event as it is about to be stored
   * @param calendar the calendar it is saved into
   * @return whether its limit may be stored above 0
   */
  private boolean canHaveCapacity(Event eventToStore, Calendar calendar) {
    return Boolean.TRUE.equals(eventToStore.getOpen()) && canBeOpen(eventToStore, calendar);
  }

  private static void checkCapacityValue(Integer capacity) {
    if (capacity != null && capacity < 0) {
      throw new IllegalArgumentException(CAPACITY_INVALID);
    }
  }

  private static int parseCapacity(String value) {
    int capacity;
    try {
      capacity = Integer.parseInt(StringUtils.trim(value));
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException(CAPACITY_INVALID);
    }
    checkCapacityValue(capacity);
    return capacity;
  }

  /**
   * @param row a stored row
   * @return whether it holds anything a limit decides: it is open, or has a
   *         limit
   */
  private static boolean holdsCapacityState(Event row) {
    return Boolean.TRUE.equals(row.getOpen()) || SeatRule.capacityOf(row) > 0;
  }

  /**
   * Whether a save of an event decides anything about a limit: the event, as
   * stored or as saved, holds one, or, for a series, one of its dates
   * individually modified does, which the series change is merged into.
   */
  private boolean reachesCapacity(Event storedEvent, Event eventToStore) {
    return holdsCapacityState(storedEvent) || holdsCapacityState(eventToStore)
        || datesHoldCapacityState(storedEvent);
  }

  private boolean datesHoldCapacityState(Event storedEvent) {
    return storedEvent.getParentId() <= 0 && storedEvent.getRecurrence() != null
        && readExceptionalOccurrences(storedEvent.getId()).stream().anyMatch(AgendaEventServiceImpl::holdsCapacityState);
  }

  /**
   * Refuses, before the first write, a change of limit that the answers do
   * not allow, and a closing that would confirm a waiting list the user did
   * not confirm (D15, M2). A limit is lowered no further than the Yes answers
   * it holds (D2); on a series, than the most Yes answers given at one of its
   * dates still to come, and at each date individually modified whose limit
   * follows the series' (D16), the refusal naming the first date that blocks.
   * A switch to a date poll is not a closing: it confirms nobody (F1).
   *
   * @param storedEvent the event as stored, read under the lock
   * @param eventToStore the event as it is about to be stored
   * @param removedIdentityIds the attendees the save removes, who hold no seat
   *          once it is done
   * @param confirmClose whether the user confirmed the closing
   * @param calendar the calendar the event is saved into
   * @param reachesDates whether the change of a series is merged into its
   *          dates individually modified
   */
  private void checkCapacityChange(Event storedEvent,
                                   Event eventToStore,
                                   Set<Long> removedIdentityIds,
                                   boolean confirmClose,
                                   Calendar calendar,
                                   boolean reachesDates) {
    int capacity = SeatRule.capacityOf(eventToStore);
    boolean series = eventToStore.getParentId() <= 0 && eventToStore.getRecurrence() != null;
    LocalDate blockingDate = null;
    if (tightens(SeatRule.capacityOf(storedEvent), capacity)) {
      if (series && storedEvent.getRecurrence() != null) {
        blockingDate = firstDateBelowSeriesFloor(storedEvent, capacity, removedIdentityIds);
      } else if (isBelowPoolFloor(storedEvent.getId(), capacity, removedIdentityIds)) {
        throw new CapacityBelowAcceptedException(null);
      }
    }
    // A save that changes the dates or the rule of a series, or removes the
    // rule, confirms its waiting list at dates the stored rule does not give:
    // every waiting row then counts
    boolean datesChanged = storedEvent.getParentId() <= 0 && storedEvent.getRecurrence() != null
        && changesDates(storedEvent, eventToStore);
    boolean confirmsWaitingList = closes(storedEvent, eventToStore)
        && hasWaitingAttendees(storedEvent, removedIdentityIds, datesChanged);
    if (series && reachesDates) {
      for (DateCapacity date : mergedDateCapacities(storedEvent, eventToStore, calendar, null, removedIdentityIds)) {
        int dateCapacity = SeatRule.capacityOf(date.after());
        if (tightens(SeatRule.capacityOf(date.before()), dateCapacity)
            && isBelowPoolFloor(date.before().getId(), dateCapacity, removedIdentityIds)) {
          LocalDate day = dayOf(storedEvent, date.before());
          blockingDate = blockingDate == null || day.isBefore(blockingDate) ? day : blockingDate;
        }
        // A date's closing confirms its waiting list as its merge does: only
        // when it removes a limit, a date over, left out above, confirming
        // nobody
        confirmsWaitingList = confirmsWaitingList
            || closes(date.before(), date.after())
                && gainsSeats(SeatRule.capacityOf(date.before()), SeatRule.capacityOf(date.after()))
                && hasWaitingAttendees(date.before(), removedIdentityIds, false);
      }
    }
    if (blockingDate != null) {
      throw new CapacityBelowAcceptedException(blockingDate);
    }
    if (confirmsWaitingList && !confirmClose) {
      throw new IllegalArgumentException(CAPACITY_CLOSE_NEEDS_CONFIRMATION);
    }
  }

  /**
   * The open flag and the limit each date individually modified of a series,
   * not over yet, holds once a change of the series is merged into it,
   * computed as the merge computes them, before any write. A date over keeps
   * its limit and its answers.
   *
   * @param from the first date a split moves under its continuation, which the
   *          merge reaches alone, compared as the move compares it; null for a
   *          change of the whole series
   * @param removedFromSeries the identities the change removes from the
   *          series, as the merge reads them (see mergeOpenAndCapacity)
   */
  private List<DateCapacity> mergedDateCapacities(Event storedSeries,
                                                  Event updatedSeries,
                                                  Calendar seriesCalendar,
                                                  ZonedDateTime from,
                                                  Set<Long> removedFromSeries) {
    List<DateCapacity> dateCapacities = new ArrayList<>();
    List<Event> rows = readExceptionalOccurrences(storedSeries.getId());
    SeriesDates seriesDates = new SeriesDates(storedSeries, () -> rows, ZonedDateTime.now(ZoneOffset.UTC));
    for (Event row : rows) {
      if (row.getOccurrence() == null || row.getOccurrence().getId() == null || seriesDates.isOver(row)
          || from != null && row.getOccurrence().getId().isBefore(from.minusHours(12))) {
        continue;
      }
      Event merged = row.clone();
      merged.setStatus(mergeOccurrenceProperty(row.getStatus(), storedSeries.getStatus(), updatedSeries.getStatus()));
      merged.setAllowAttendeeToUpdate(mergeOccurrenceProperty(row.isAllowAttendeeToUpdate(),
                                                              storedSeries.isAllowAttendeeToUpdate(),
                                                              updatedSeries.isAllowAttendeeToUpdate()));
      merged.setAllowAttendeeToInvite(mergeOccurrenceProperty(row.isAllowAttendeeToInvite(),
                                                              storedSeries.isAllowAttendeeToInvite(),
                                                              updatedSeries.isAllowAttendeeToInvite()));
      mergeOpenAndCapacity(merged, storedSeries, updatedSeries, seriesCalendar, false, removedFromSeries);
      dateCapacities.add(new DateCapacity(row, merged));
    }
    return dateCapacities;
  }

  /**
   * @return whether a limit is below the Yes answers of one pool: an event of
   *         no series, or one date's own row
   */
  private boolean isBelowPoolFloor(long poolId, int capacity, Set<Long> removedIdentityIds) {
    int accepted = SeatRule.acceptedAt(keptRows(poolId, EventAttendeeResponse.ACCEPTED, removedIdentityIds), null, 0);
    if (accepted > capacity) {
      LOG.debug("Event {}: a limit of {} is below its {} accepted participants", poolId, capacity, accepted);
      return true;
    }
    return false;
  }

  /**
   * @return the day, in the series' zone, of the first date of a series still
   *         to come that has no row of its own and holds more Yes answers than
   *         the limit (D16), or null when there is none
   */
  private LocalDate firstDateBelowSeriesFloor(Event series, int capacity, Set<Long> removedIdentityIds) {
    List<EventAttendee> acceptedRows = keptRows(series.getId(), EventAttendeeResponse.ACCEPTED, removedIdentityIds);
    return firstDateBelowFloor(series, acceptedRows, null, capacity);
  }

  /**
   * @param series the series whose dates are counted
   * @param acceptedRows the Yes rows counted on its dates
   * @param from the first date counted, null for the series' first one
   * @param capacity the limit
   * @return the day, in the series' zone, of the first date from the one
   *         given, still to come and with no row of its own, that holds more
   *         Yes answers than the limit (D16), or null when there is none
   */
  private LocalDate firstDateBelowFloor(Event series, List<EventAttendee> acceptedRows, ZonedDateTime from, int capacity) {
    long seriesId = series.getId();
    if (acceptedRows.isEmpty()) {
      return null;
    }
    SeriesDates seriesDates = new SeriesDates(series,
                                              () -> agendaEventStorage.getExceptionalOccurrences(seriesId),
                                              ZonedDateTime.now(ZoneOffset.UTC));
    // The stretches come in order: the first that blocks holds the first date
    for (SeatStretch stretch : SeatRule.stretches(acceptedRows, from, null)) {
      ZonedDateTime date = seriesDates.firstCountedDate(stretch.from(), stretch.until());
      int accepted = date == null ? 0 : SeatRule.acceptedAt(acceptedRows, date, 0);
      if (accepted > capacity) {
        LOG.debug("Event {}: a limit of {} is below the {} accepted participants of its date {}",
                  seriesId,
                  capacity,
                  accepted,
                  date);
        return Utils.getSeriesDate(series, date);
      }
    }
    return null;
  }

  /**
   * @return the day, in the series' zone, a date of a series with a row of its
   *         own stands on: a date moved at its own start, any other where its
   *         id puts it
   */
  private static LocalDate dayOf(Event series, Event dateRow) {
    return Utils.getSeriesDate(series,
                               dateRow.getOccurrence().isDatesModified() ? dateRow.getStart()
                                                                         : dateRow.getOccurrence().getId());
  }

  /**
   * @param pool the pool as stored
   * @param removedIdentityIds the attendees the save removes
   * @param datesChanged whether the save changes the dates or the rule of the
   *          series
   * @return whether a closing of the pool would confirm someone waiting: on a
   *         series whose dates the save keeps, a waiting row is confirmed only
   *         at a date of its range still to come with no row of its own, as
   *         its promotion reads it
   */
  private boolean hasWaitingAttendees(Event pool, Set<Long> removedIdentityIds, boolean datesChanged) {
    List<EventAttendee> waitingRows = keptRows(pool.getId(), EventAttendeeResponse.WAITING, removedIdentityIds);
    if (waitingRows.isEmpty() || pool.getParentId() > 0 || pool.getRecurrence() == null || datesChanged) {
      return !waitingRows.isEmpty();
    }
    SeriesDates seriesDates = new SeriesDates(pool,
                                              () -> agendaEventStorage.getExceptionalOccurrences(pool.getId()),
                                              ZonedDateTime.now(ZoneOffset.UTC));
    return waitingRows.stream()
                      .anyMatch(row -> seriesDates.firstCountedDate(row.getFromOccurrenceId(), row.getUntilOccurrenceId()) != null);
  }

  /**
   * @return whether a save of a series changes its dates: its rule, as the
   *         storage writes it, its times, its zone or its all-day flag
   */
  private boolean changesDates(Event storedSeries, Event series) {
    String storedRule = storedSeries.getRecurrence() == null ? null : storedSeries.getRecurrence().getRrule();
    String rule = series.getRecurrence() == null ? null
                                                 : Utils.getICalendarRecur(series.getRecurrence(), series.getTimeZoneId())
                                                        .toString();
    return !StringUtils.equals(storedRule, rule) || !isSameInstant(storedSeries.getStart(), series.getStart())
        || !isSameInstant(storedSeries.getEnd(), series.getEnd())
        || !Objects.equals(storedSeries.getTimeZoneId(), series.getTimeZoneId())
        || storedSeries.isAllDay() != series.isAllDay();
  }

  private List<EventAttendee> keptRows(long poolId, EventAttendeeResponse response, Set<Long> removedIdentityIds) {
    return attendeeService.getEventAttendees(poolId, response)
                          .getEventAttendees()
                          .stream()
                          .filter(row -> !removedIdentityIds.contains(row.getIdentityId()))
                          .toList();
  }

  /**
   * @return the identities a save of the attendee list given removes from the
   *         event: everyone when it gives none, as saving it does
   */
  private Set<Long> removedIdentityIds(long eventId, List<EventAttendee> attendees) {
    Set<Long> removedIdentityIds = attendeeIdentityIds(attendeeService.getEventAttendees(eventId).getEventAttendees());
    removedIdentityIds.removeAll(attendeeIdentityIds(attendees));
    return removedIdentityIds;
  }

  /**
   * Refuses, before the first write, a save that would leave a person from
   * outside the platform on an open row: the row the save writes, or a date of
   * the series opened on its own, which every person the series gains reaches
   * (applySeriesMembershipChange). An event already open is refused as an
   * addition, one the save opens as an opening. A move of dates writes no
   * series: only its dates are judged.
   *
   * @param storedRow the row as stored, the series for a split or a move of
   *          its dates
   * @param rowToWrite the row the save writes, the continuation for a split,
   *          the series the dates move under for a move
   * @param attendees the attendees the row written will hold, the series the
   *          dates move under holds for a move
   * @param datesFrom the first date the people the series gains reach, null
   *          for every date; unused when the row written is no series
   */
  private void checkExternalGuests(Event storedRow,
                                   Event rowToWrite,
                                   List<EventAttendee> attendees,
                                   ZonedDateTime datesFrom) {
    boolean move = rowToWrite.getId() > 0 && rowToWrite.getId() != storedRow.getId();
    if (!move && Boolean.TRUE.equals(rowToWrite.getOpen()) && Utils.holdsExternalGuest(identityManager, attendees)) {
      throw new IllegalArgumentException(Boolean.TRUE.equals(storedRow.getOpen()) ? Utils.EXTERNAL_GUEST_NOT_ALLOWED
                                                                                 : Utils.EXTERNAL_GUESTS_INVITED);
    }
    if (rowToWrite.getParentId() > 0 || rowToWrite.getRecurrence() == null && storedRow.getRecurrence() == null) {
      return;
    }
    Set<Long> held = attendeeIdentityIds(attendeeService.getEventAttendees(storedRow.getId()).getEventAttendees());
    Set<Long> gained = attendeeIdentityIds(attendees);
    gained.removeAll(held);
    if (gained.stream().noneMatch(identityId -> Utils.isExternalGuest(Utils.getIdentityById(identityManager, identityId)))) {
      return;
    }
    Set<Long> removed = new HashSet<>(held);
    removed.removeAll(attendeeIdentityIds(attendees));
    Calendar seriesCalendar = agendaCalendarService.getCalendarById(rowToWrite.getCalendarId());
    List<Event> datesReached = readExceptionalOccurrences(storedRow.getId()).stream()
                                                                            .filter(date -> reachedFrom(date, datesFrom))
                                                                            .collect(Collectors.toCollection(ArrayList::new));
    if (move && !datesReached.isEmpty()) {
      // A move of dates that moves one: the merge then goes over every date
      // the series they move under holds, its own ones as well, and gives
      // each the same people
      datesReached.addAll(readExceptionalOccurrences(rowToWrite.getId()));
    }
    // A date is judged as the merge leaves it, before the people the series
    // gains reach it: one the new recurrence no longer produces is deleted;
    // one that follows the series takes its new flag, and one the change makes
    // a poll's or lets participants modify or invite is closed. A date the
    // merge deletes for carrying nothing of its own is judged as kept: it
    // follows the series, which a guest can only reach open stored so before
    // such guests were kept out of open events, and then shows that open date
    // The rules are compared as the merge compares them, as stored: the rule
    // string of a row the save writes is the one the storage writes from its
    // fields, whatever string the caller sent with them (none from REST, the
    // one read before an edit made in place); a move writes no series, whose
    // rule is compared as it is stored
    Event written = rowToWrite.clone();
    if (!move && written.getRecurrence() != null) {
      written.getRecurrence().setRrule(Utils.getICalendarRecur(written.getRecurrence(), written.getTimeZoneId()).toString());
    }
    boolean datesOrRuleChanged = datesOrRuleChanged(storedRow, written);
    if (datesReached.stream().anyMatch(date -> {
      if (date.getOccurrence() == null || date.getOccurrence().getId() == null
          || datesOrRuleChanged && getDateStillProduced(storedRow, rowToWrite, date.getOccurrence().getId(), List.of()) == null) {
        return false;
      }
      Event merged = date.clone();
      mergeOpenRuleProperties(merged, storedRow, rowToWrite);
      return openAfterMerge(merged, storedRow, rowToWrite, seriesCalendar, removed);
    })) {
      throw new IllegalArgumentException(Utils.EXTERNAL_GUEST_NOT_ALLOWED);
    }
  }

  private boolean reachedFrom(Event date, ZonedDateTime datesFrom) {
    if (datesFrom == null) {
      return true;
    }
    // Matched as the dates a split moves are: within 12 hours, which an all-day
    // date stored at its UTC midnight needs
    return date.getOccurrence() != null && date.getOccurrence().getId() != null
        && !date.getOccurrence().getId().isBefore(datesFrom.minusHours(12));
  }

  /**
   * After a row's limit changed: the waiting list takes the seats the change
   * gives; then the row's reached mark is written from the answers it holds,
   * a limit written never reporting itself reached (D7): set while the row is
   * full, so that no Yes given again reports it, cleared while a seat is
   * free, so that the answer filling it does. For a series whose change
   * reaches the dates it stores, the caller writes the mark instead, once
   * those dates have decided their seats under the limit.
   *
   * @param before the row before the change
   * @param after the row as stored
   */
  private void applyCapacityChange(Event before, Event after) {
    promoteOnCapacityChange(before, after);
    if (SeatRule.capacityOf(before) != SeatRule.capacityOf(after)) {
      writeCapacityReachedDate(after.getId());
    }
  }

  /**
   * After a row's limit changed: the waiting list takes the seats a higher
   * limit, no limit or a closing gives (D4, D15), unless the row became a
   * date poll, which confirms nobody (F1).
   *
   * @param before the row before the change
   * @param after the row as stored
   */
  private void promoteOnCapacityChange(Event before, Event after) {
    if (gainsSeats(SeatRule.capacityOf(before), SeatRule.capacityOf(after)) && after.getStatus() != EventStatus.TENTATIVE) {
      promoteWaitingAttendees(after.getId());
    }
  }

  /**
   * After a stored date's write moved it into the dates its series reports
   * (D21), a limit of its own taken back or the date confirmed again: full
   * under the series' limit, the series is marked silently, a limit written
   * never reporting itself reached (D7). A write that leaves the date where
   * it was, or takes it out of those dates, a limit of its own given or the
   * date cancelled, leaves the series' mark alone: the series' limit stands,
   * and only a write of that limit or a reset clears its mark (D7). Under
   * the series' lock, which a date's write takes.
   *
   * @param before the row before the write
   * @param after the row as stored
   */
  private void markSeriesReachedByDateJoined(Event before, Event after) {
    if (after.getParentId() <= 0) {
      return;
    }
    Event series = agendaEventStorage.getEventById(after.getParentId());
    if (series == null) {
      return;
    }
    int seriesCapacity = SeatRule.capacityOf(series);
    if (!AgendaEventAttendeeServiceImpl.reportsThroughSeries(before, seriesCapacity)
        && AgendaEventAttendeeServiceImpl.reportsThroughSeries(after, seriesCapacity)) {
      ((AgendaEventAttendeeServiceImpl) attendeeService).markSeriesReachedByDateJoined(series, after);
    }
  }

  private void promoteWaitingAttendees(long eventId) {
    // Not part of the attendee service's contract: a promotion runs only
    // inside the decide step that gave the seats
    ((AgendaEventAttendeeServiceImpl) attendeeService).promoteWaitingAttendees(eventId);
  }

  private void writeCapacityReachedDate(long eventId) {
    // Not part of the attendee service's contract either: the mark is written
    // inside the decide step that wrote the limit
    ((AgendaEventAttendeeServiceImpl) attendeeService).writeCapacityReachedDate(eventId);
  }

  /**
   * @param attendees an event's attendee rows, read before a change is saved
   * @return the identities among them whose answer is
   *         {@link EventAttendeeResponse#ACCEPTED}: what a move starts over, so
   *         that a listener of the change still knows who had accepted
   */
  private static Set<Long> acceptedIdentityIds(List<EventAttendee> attendees) {
    return attendees.stream()
                    .filter(attendee -> attendee.getResponse() == EventAttendeeResponse.ACCEPTED)
                    .map(EventAttendee::getIdentityId)
                    .collect(Collectors.toSet());
  }

  /**
   * @param before the attendee rows before a change
   * @param after the rows since
   * @return the identities the change left out
   */
  private Set<Long> leftOut(List<EventAttendee> before, List<EventAttendee> after) {
    Set<Long> leftOut = new HashSet<>(attendeeIdentityIds(before));
    leftOut.removeAll(attendeeIdentityIds(after));
    return leftOut;
  }

  private void resetResponses(long eventId, Set<Long> keptIdentityIds) {
    // The step's own reset, not the service's, which would take the lock this
    // step already holds
    ((AgendaEventAttendeeServiceImpl) attendeeService).resetResponses(eventId, keptIdentityIds);
  }

  private List<EventAttendee> continuationRows(long seriesId,
                                               ZonedDateTime splitFrom,
                                               List<Long> addedIdentityIds,
                                               Set<Long> removedIdentityIds) {
    return ((AgendaEventAttendeeServiceImpl) attendeeService).continuationRows(seriesId,
                                                                                splitFrom,
                                                                                addedIdentityIds,
                                                                                removedIdentityIds);
  }

  private void saveContinuationRows(long continuationId, List<EventAttendee> rows) {
    ((AgendaEventAttendeeServiceImpl) attendeeService).saveContinuationRows(continuationId, rows);
  }

  private void endSeriesRowsAt(long seriesId, ZonedDateTime splitFrom) {
    ((AgendaEventAttendeeServiceImpl) attendeeService).endSeriesRowsAt(seriesId, splitFrom);
  }

  /**
   * @return whether a save turns an event into a date poll
   */
  private static boolean becomesDatePoll(Event before, Event after) {
    return before.getStatus() != EventStatus.TENTATIVE && after.getStatus() == EventStatus.TENTATIVE;
  }

  /**
   * @return whether a limit is set, or lowered: no limit holds no floor
   */
  private static boolean tightens(int capacityBefore, int capacityAfter) {
    return capacityAfter > 0 && (capacityBefore == 0 || capacityAfter < capacityBefore);
  }

  /**
   * @return whether a limit is raised or removed
   */
  private static boolean gainsSeats(int capacityBefore, int capacityAfter) {
    return capacityBefore > 0 && (capacityAfter == 0 || capacityAfter > capacityBefore);
  }

  /**
   * @return whether a save closes an open row, a switch to a date poll aside
   */
  private static boolean closes(Event before, Event after) {
    return Boolean.TRUE.equals(before.getOpen()) && !Boolean.TRUE.equals(after.getOpen())
        && after.getStatus() != EventStatus.TENTATIVE;
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public List<EventSearchResult> search(AgendaEventSearchFilter filter) {
    if (filter.getUserTimeZone() == null) {
      filter.setUserTimeZone(ZoneOffset.UTC);
    }
    // The calendars shared with the reader (EXO-90357) are the service's to
    // name, never the client's: set here from the share records, and only
    // when the search is not restricted to spaces — a shared calendar is
    // nobody's space
    List<Long> sharedCalendarIds = CollectionUtils.isEmpty(filter.getSpaceIdentityIds())
                                                                                        ? calendarShareAccess.getSharedCalendarIds(filter.getCurrentUserId())
                                                                                        : Collections.emptyList();
    filter.setSharedCalendarIds(sharedCalendarIds);

    List<EventSearchResult> found = agendaSearchConnector.search(filter);
    List<EventSearchResult> results = new ArrayList<>();
    int refusedDates = showNextDates(found, filter, results, 0);
    // A page shorter than its limit reads as the last one: the first page is
    // completed for the series left out of it, from whole pages of the index,
    // since several in a row may be left out too
    int offset = filter.getLimit();
    boolean lastPage = filter.getOffset() > 0 || found.size() < filter.getLimit();
    for (int read = 0; read < MAX_COMPLETING_READS && !lastPage && results.size() < filter.getLimit(); read++) {
      AgendaEventSearchFilter next = new AgendaEventSearchFilter(filter.getCurrentUserId(),
                                                                 filter.getUserTimeZone(),
                                                                 filter.getTerm(),
                                                                 filter.getSpaceIdentityIds(),
                                                                 filter.getSortFiled(),
                                                                 filter.getSortDirection(),
                                                                 offset,
                                                                 filter.getLimit());
      next.setSharedCalendarIds(sharedCalendarIds);
      found = agendaSearchConnector.search(next);
      refusedDates = showNextDates(found, filter, results, refusedDates);
      offset += filter.getLimit();
      lastPage = found.size() < filter.getLimit();
    }
    return results;
  }

  /**
   * Adds what the index found to the results, as their reader may see it, each
   * series at its next date, without the series that have none to show nor a
   * meeting already there. Stops at the search's limit. The stored dates of all
   * the series are read at once, and so are the attendees of the dates looked
   * at first; the access to each date shown is decided on that date.
   *
   * @param found what the index found
   * @param filter the search
   * @param results the results so far, which get the new ones
   * @param refusedDates how many dates its reader may not see the search passed
   *          over so far
   * @return how many it passed over once these are added
   */
  private int showNextDates(List<EventSearchResult> found,
                            AgendaEventSearchFilter filter,
                            List<EventSearchResult> results,
                            int refusedDates) {
    Set<Long> shownIds = results.stream().map(EventSearchResult::getId).collect(Collectors.toSet());
    Map<Long, NextDate> nextDates = readNextDates(found.stream()
                                                       .filter(hit -> hit.isRecurrent() && !shownIds.contains(hit.getId()))
                                                       .map(EventSearchResult::getId)
                                                       .distinct()
                                                       .toList());
    // The access to a hit of a shared calendar is read too, to mask it
    List<Long> readIds = Stream.concat(nextDates.values().stream().flatMap(NextDate::readIds),
                                       found.stream()
                                            .filter(hit -> filter.getSharedCalendarIds().contains(hit.getCalendarId()))
                                            .map(EventSearchResult::getId))
                               .distinct()
                               .toList();
    Map<Long, EventAttendeeList> readAttendees = new HashMap<>(attendeeService.getEventAttendeesByEventIds(readIds));
    // A date looked at after a refused one is read alone: few are, by the limit
    LongPredicate isInvitee = eventId -> Utils.isEventAttendee(identityManager,
                                                               spaceService,
                                                               filter.getCurrentUserId(),
                                                               readAttendees.computeIfAbsent(eventId,
                                                                                             attendeeService::getEventAttendees));
    for (EventSearchResult hit : found) {
      if (filter.getLimit() > 0 && results.size() >= filter.getLimit()) {
        break;
      }
      if (!shownIds.add(hit.getId())) {
        continue;
      }
      EventSearchResult event = maskSearchResult(hit, filter.getSharedCalendarIds(), filter.getCurrentUserId(), isInvitee);
      NextDate nextDate = nextDates.get(event.getId());
      boolean shown = nextDate == null || showNextDate(event, nextDate, filter, isInvitee, MAX_REFUSED_DATES - refusedDates);
      if (shown) {
        results.add(event);
      }
      refusedDates += nextDate == null ? 0 : nextDate.getRefused();
    }
    return refusedDates;
  }

  /**
   * @param seriesIds the series a search found
   * @return the next date of each, by the series' id, those that are no longer
   *         series left out
   */
  private Map<Long, NextDate> readNextDates(List<Long> seriesIds) {
    Map<Long, List<Event>> rows = agendaEventStorage.getExceptionalOccurrencesOfSeries(seriesIds);
    ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
    Map<Long, NextDate> nextDates = new HashMap<>();
    for (Long seriesId : seriesIds) {
      Event series = agendaEventStorage.getEventById(seriesId);
      if (series != null && series.getRecurrence() != null) {
        nextDates.put(seriesId, new NextDate(series, rows.getOrDefault(seriesId, List.of()), now));
      }
    }
    return nextDates;
  }

  /**
   * Shows a series found by a search at its next date: the first one neither
   * over nor cancelled that its reader may see, with or without a row of its
   * own, as it is now; its last one once the series has ended.
   *
   * @param result the series found, whose dates and texts become those of the
   *          date
   * @param next the next date of the series, moved past the refused ones
   * @param filter the search: its reader, their time zone, and the spaces it
   *          is restricted to, whose calendars the date must be in too
   * @param isInvitee whether the reader is invited to an event, by its id
   * @param refusedLeft how many more refused dates the search may pass over
   * @return false when the reader has no date to see: every one is cancelled,
   *         or the ones looked at are not theirs
   */
  private boolean showNextDate(EventSearchResult result,
                               NextDate next,
                               AgendaEventSearchFilter filter,
                               LongPredicate isInvitee,
                               int refusedLeft) {
    Event series = next.getSeries();
    while (next.getOccurrenceId() != null) {
      Event row = next.getRow();
      if (row != null && row.getStatus() == EventStatus.CANCELLED) {
        return false;
      }
      if (row == null || row.getCalendarId() == series.getCalendarId() || isInSearchedSpaces(row, filter)) {
        try {
          Event date = readOccurrence(series,
                                      row,
                                      next.getOccurrenceId(),
                                      filter.getUserTimeZone(),
                                      filter.getCurrentUserId(),
                                      isInvitee);
          if (date != null) {
            showDate(result, series, date);
          }
          return true;
        } catch (IllegalAccessException e) {
          if (row == null) {
            return false;
          }
        }
      }
      // The reader was taken out of that date, or it is in another space than
      // the ones searched
      if (next.getRefused() >= refusedLeft) {
        return false;
      }
      next.passOver();
    }
    return true;
  }

  /**
   * @param date the row of a date, which may be in another calendar than its
   *          series
   * @param filter a search
   * @return whether the search, when restricted to spaces, reaches the
   *         calendar of that date
   */
  private boolean isInSearchedSpaces(Event date, AgendaEventSearchFilter filter) {
    if (CollectionUtils.isEmpty(filter.getSpaceIdentityIds())) {
      return true;
    }
    Calendar calendar = agendaCalendarService.getCalendarById(date.getCalendarId());
    return calendar != null && filter.getSpaceIdentityIds().contains(calendar.getOwnerId());
  }

  /**
   * Gives a series found by a search the hours of one of its dates, the texts
   * that date changed alone, and what its reader may see of that date, which
   * may be more or less than of the series.
   *
   * @param result the series found
   * @param series the series, as stored
   * @param date the date, as its reader may see it
   */
  private void showDate(EventSearchResult result, Event series, Event date) {
    result.setStart(date.getStart());
    result.setEnd(date.getEnd());
    result.setShownDate(date);
    result.setSeriesMasked(result.isMasked());
    if (date.isMasked()) {
      result.setSummary(null);
      result.setDescription(null);
      result.setLocation(null);
      result.setExcerpts(Collections.emptyList());
      result.setMasked(true);
    } else if (result.isMasked()) {
      result.setSummary(date.getSummary());
      result.setDescription(date.getDescription());
      result.setLocation(date.getLocation());
      result.setVisibility(date.getVisibility());
      result.setMasked(false);
    } else {
      if (!StringUtils.equals(series.getSummary(), date.getSummary())) {
        result.setSummary(date.getSummary());
      }
      boolean sameDescription = StringUtils.equals(series.getDescription(), date.getDescription());
      boolean sameLocation = StringUtils.equals(series.getLocation(), date.getLocation());
      if (!sameDescription) {
        result.setDescription(date.getDescription());
      }
      if (!sameLocation) {
        result.setLocation(date.getLocation());
      }
      if (!sameDescription || !sameLocation) {
        // They quote the texts of the series
        result.setExcerpts(Collections.emptyList());
      }
    }
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public List<Event> getEventOccurrencesInPeriod(Event recurrentEvent,
                                                 ZonedDateTime start,
                                                 ZonedDateTime end,
                                                 ZoneId timezone,
                                                 int limit) {
    if (recurrentEvent == null) {
      throw new IllegalArgumentException("recurrentEvent is mandatory");
    }
    if (start == null) {
      throw new IllegalArgumentException("start is mandatory");
    }
    if (timezone == null) {
      throw new IllegalArgumentException("timezone is mandatory");
    }
    if (end == null && limit == 0) {
      throw new IllegalArgumentException("whether use end or limit");
    }

    LocalDate startDate = start.withZoneSameInstant(timezone).toLocalDate();
    LocalDate endDate = end == null ? null : end.withZoneSameInstant(timezone).toLocalDate();

    List<Event> occurrences = Utils.getOccurrences(recurrentEvent,
                                                   startDate,
                                                   endDate,
                                                   limit);
    if (!occurrences.isEmpty()) {
      ZonedDateTime endDateOfOccurrences = endDate == null ? null : endDate.atStartOfDay(ZoneOffset.UTC);
      if (endDateOfOccurrences == null) {
        Event eventWithMaxDate = occurrences.stream()
                                            .max((event1, event2) -> event1.getEnd().compareTo(event2.getEnd()))
                                            .orElse(null);
        endDateOfOccurrences = eventWithMaxDate.getEnd(); // NOSONAR
        endDateOfOccurrences = endDateOfOccurrences.withZoneSameInstant(timezone)
                                                   .toLocalDate()
                                                   .atStartOfDay(ZoneOffset.UTC)
                                                   .plusDays(1);
      }
      ZonedDateTime startOfDay = startDate.atStartOfDay(ZoneOffset.UTC);
      ZonedDateTime endOfDay = endDateOfOccurrences;
      occurrences = filterExceptionalEvents(recurrentEvent, occurrences, startOfDay, endOfDay.plusDays(1));
    }
    occurrences.forEach(occurrence -> adjustEventDatesForRead(occurrence, timezone));
    return limit > 0 && occurrences.size() > limit ? occurrences.subList(0, limit) : occurrences;
  }

  @Override
  public void selectEventDateOption(long eventId, long dateOptionId, long userIdentityId) throws ObjectNotFoundException,
                                                                                          IllegalAccessException {
    Event event = agendaEventStorage.getEventById(eventId);
    if (event == null) {
      throw new ObjectNotFoundException("Event with id " + eventId + " not found");
    }
    if (event.getStatus() != EventStatus.TENTATIVE) {
      throw new IllegalStateException("Event with id " + eventId + " has a different event status than 'TENTATIVE': "
          + event.getStatus());
    }

    if (!canUpdateEvent(event, userIdentityId)) {
      throw new IllegalAccessException("User " + userIdentityId + " can't update event with id " + eventId);
    }

    EventDateOption dateOption = datePollService.getEventDateOption(dateOptionId, ZoneOffset.UTC);
    if (dateOption == null) {
      throw new ObjectNotFoundException("Event Date Option with id " + dateOptionId + " not found");
    }
    if (dateOption.getEventId() != eventId) {
      throw new IllegalStateException("Event Date Option with id " + dateOptionId + " has different event id than " + eventId);
    }
    try {
      decideSteps.<Void, ObjectNotFoundException, IllegalAccessException> decide(DecideSteps.targetOf(event), () -> {
        writeSelectedEventDateOption(eventId, dateOption, userIdentityId);
        return null;
      });
    } catch (ResolveAgainException e) {
      throw new ObjectNotFoundException("Event with id " + eventId + " not found");
    }
  }

  private void writeSelectedEventDateOption(long eventId,
                                            EventDateOption dateOption,
                                            long userIdentityId) throws ObjectNotFoundException, IllegalAccessException {
    Event event = agendaEventStorage.getEventById(eventId);
    if (event.getStatus() != EventStatus.TENTATIVE) {
      throw new IllegalStateException("Event with id " + eventId + " has a different event status than 'TENTATIVE': "
          + event.getStatus());
    }
    long dateOptionId = dateOption.getId();
    event.setStart(dateOption.getStart());
    event.setEnd(dateOption.getEnd());
    event.setAllDay(dateOption.isAllDay());
    event.setStatus(EventStatus.CONFIRMED);
    event.setModifierId(userIdentityId);

    Event updatedEvent = agendaEventStorage.updateEvent(event);

    List<EventReminder> allReminders = reminderService.getEventReminders(eventId);
    reminderService.saveEventReminders(updatedEvent, allReminders);

    attendeeService.resetEventResponses(eventId, Collections.singleton(userIdentityId));
    // The ACCEPTED answer given to the confirming user by the platform is saved, but it is not a user response, so it is not broadcast as one
    attendeeService.sendEventResponse(eventId, userIdentityId, EventAttendeeResponse.ACCEPTED, false);
    List<EventAttendee> eventAttendees = attendeeService.getEventAttendees(eventId).getEventAttendees();
    datePollService.selectEventDateOption(dateOptionId);

    Set<AgendaEventModificationType> modificationTypes = new HashSet<>();
    modificationTypes.add(AgendaEventModificationType.UPDATED);
    modificationTypes.add(AgendaEventModificationType.DATE_OPTION_SELECTED);
    modificationTypes.add(AgendaEventModificationType.SWITCHED_DATE_POLL_TO_EVENT);
    AgendaEventModification eventModifications = new AgendaEventModification(eventId,
                                                                             event.getCalendarId(),
                                                                             userIdentityId,
                                                                             modificationTypes);
    attendeeService.sendInvitations(event, eventAttendees, eventModifications);
    Utils.broadcastEvent(listenerService, Utils.POST_UPDATE_AGENDA_EVENT_EVENT, eventModifications, null);
  }

  @Override
  public List<Event> getPendingEvents(List<Long> ownerIds,
                                      long userIdentityId,
                                      ZoneId userTimeZone,
                                      int offset,
                                      int limit) throws Exception {
    return getPendingEvents(ownerIds, userIdentityId, userTimeZone, offset, limit, new HashMap<>());
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public List<Event> getPendingEvents(List<Long> ownerIds,
                                      long userIdentityId,
                                      ZoneId userTimeZone,
                                      int offset,
                                      int limit,
                                      Map<Long, EventAttendeeList> attendeesByEventId) throws Exception {
    Identity userIdentity = identityManager.getIdentity(String.valueOf(userIdentityId));
    if (userIdentity == null) {
      throw new IllegalStateException("User with identity id " + userIdentityId + " doesn't exist");
    }

    if (ownerIds != null) {
      for (Long ownerId : ownerIds) {
        if (!Utils.canAccessCalendar(identityManager, spaceService, ownerId, userIdentityId)) {
          throw new IllegalAccessException("User '" + userIdentity.getId() + "' is not allowed to access calendar of identity '"
              + ownerIds + "'");
        }
      }
    }

    List<Long> attendeeIds = Utils.getCalendarOwnersOfUser(spaceService, identityManager, userIdentity);
    List<Long> calenderIds = getUserCalenders(userIdentity);
    List<Long> eventIds = this.agendaEventStorage.getPendingEventIds(userIdentityId,
                                                                     ownerIds,
                                                                     attendeeIds,
                                                                     calenderIds,
                                                                     offset,
                                                                     limit);
    return computeEventsProperties(eventIds, null, null, userTimeZone, true, limit, userIdentity, null, null, attendeesByEventId);
  }

  @Override
  public long countPendingEvents(List<Long> ownerIds, long userIdentityId) throws Exception {
    Identity userIdentity = identityManager.getIdentity(String.valueOf(userIdentityId));
    if (userIdentity == null) {
      throw new IllegalStateException("User with identity id " + userIdentityId + " doesn't exist");
    }

    if (ownerIds != null) {
      for (Long ownerId : ownerIds) {
        if (!Utils.canAccessCalendar(identityManager, spaceService, ownerId, userIdentityId)) {
          throw new IllegalAccessException("User '" + userIdentity.getId() + "' is not allowed to access calendar of identity '"
              + ownerIds + "'");
        }
      }
    }
    List<Long> attendeeIds = Utils.getCalendarOwnersOfUser(spaceService, identityManager, userIdentity);
    List<Long> calenderIds = getUserCalenders(userIdentity);
    return this.agendaEventStorage.countPendingEvents(userIdentityId, ownerIds, attendeeIds, calenderIds);
  }

  @Override
  public List<Event> getEventDatePolls(EventFilter eventFilter,
                                       ZoneId userTimeZone,
                                       long userIdentityId) throws IllegalAccessException {
    return getEventDatePolls(eventFilter, userTimeZone, userIdentityId, new HashMap<>());
  }

  /**
   * {@inheritDoc}
   */
  @Override
  public List<Event> getEventDatePolls(EventFilter eventFilter,
                                       ZoneId userTimeZone,
                                       long userIdentityId,
                                       Map<Long, EventAttendeeList> attendeesByEventId) throws IllegalAccessException {
    Identity userIdentity = identityManager.getIdentity(String.valueOf(userIdentityId));
    if (userIdentity == null) {
      throw new IllegalStateException("User with identity id " + userIdentityId + " doesn't exist");
    }

    List<Long> ownerIds = eventFilter.getOwnerIds();
    if (ownerIds != null) {
      for (Long ownerId : ownerIds) {
        if (!Utils.canAccessCalendar(identityManager, spaceService, ownerId, userIdentityId)) {
          throw new IllegalAccessException("User '" + userIdentity.getId() + "' is not allowed to access calendar of identity '"
              + ownerIds + "'");
        }
      }
    }

    List<Long> attendeeIds = Utils.getCalendarOwnersOfUser(spaceService, identityManager, userIdentity);
    List<Long> eventIds = null;
    if (eventFilter.isUseDates()) {
      eventIds = this.agendaEventStorage.getEventDatePollIds(userIdentityId,
                                                             ownerIds,
                                                             attendeeIds,
                                                             eventFilter.getStart(),
                                                             eventFilter.getEnd());
    } else {
      eventIds = this.agendaEventStorage.getEventDatePollIds(userIdentityId,
                                                             ownerIds,
                                                             attendeeIds,
                                                             eventFilter.getOffset(),
                                                             eventFilter.getLimit());
    }
    return computeEventsProperties(eventIds,
                                   null,
                                   null,
                                   userTimeZone,
                                   true,
                                   eventFilter.getLimit(),
                                   userIdentity,
                                   null,
                                   null,
                                   attendeesByEventId);
  }

  @Override
  public long countEventDatePolls(List<Long> ownerIds, long userIdentityId) throws IllegalAccessException {
    Identity userIdentity = identityManager.getIdentity(String.valueOf(userIdentityId));
    if (userIdentity == null) {
      throw new IllegalStateException("User with identity id " + userIdentityId + " doesn't exist");
    }

    if (ownerIds != null) {
      for (Long ownerId : ownerIds) {
        if (!Utils.canAccessCalendar(identityManager, spaceService, ownerId, userIdentityId)) {
          throw new IllegalAccessException("User '" + userIdentity.getId() + "' is not allowed to access calendar of identity '"
              + ownerIds + "'");
        }
      }
    }
    List<Long> attendeeIds = Utils.getCalendarOwnersOfUser(spaceService, identityManager, userIdentity);
    return this.agendaEventStorage.countEventDatePolls(ownerIds, attendeeIds);
  }

  private void checkAndComputeDateOptions(Event event, List<EventDateOption> dateOptions) throws AgendaException {
    if (dateOptions != null && dateOptions.size() == 1) {
      EventDateOption eventDateOption = dateOptions.get(0);
      event.setStart(eventDateOption.getStart());
      event.setEnd(eventDateOption.getEnd());
      event.setAllDay(eventDateOption.isAllDay());

      dateOptions.clear();
    }

    if (dateOptions == null || dateOptions.isEmpty()) {
      if (event.getStart() == null) {
        throw new AgendaException(AgendaExceptionType.EVENT_START_DATE_MANDATORY);
      }
      if (event.getEnd() == null) {
        throw new AgendaException(AgendaExceptionType.EVENT_END_DATE_MANDATORY);
      }
      if (event.getStart().isAfter(event.getEnd())) {
        throw new AgendaException(AgendaExceptionType.EVENT_START_DATE_BEFORE_END_DATE);
      }

      if (event.getStatus() == null || event.getStatus() == EventStatus.TENTATIVE) {
        event.setStatus(EventStatus.CONFIRMED);
      }
    } else {
      event.setStart(getMinOptionStartDate(dateOptions));
      event.setEnd(getMaxOptionEndDate(dateOptions));
      event.setStatus(EventStatus.TENTATIVE);

      for (EventDateOption dateOption : dateOptions) {
        if (dateOption.getStart() == null) {
          throw new AgendaException(AgendaExceptionType.EVENT_DATE_OPTION_START_DATE_MANDATORY);
        }
        if (dateOption.getEnd() == null) {
          throw new AgendaException(AgendaExceptionType.EVENT_DATE_OPTION_END_DATE_MANDATORY);
        }
        if (dateOption.getStart().isAfter(dateOption.getEnd())) {
          throw new AgendaException(AgendaExceptionType.EVENT_DATE_OPTION_START_DATE_BEFORE_END_DATE);
        }
      }
    }
  }

  private ZonedDateTime getMaxEndDate(EventFilter eventFilter, ZoneId userTimeZone) {
    int initialSize = 0;
    int storageLimit = eventFilter.getLimit();
    List<Event> events = null;
    do {
      initialSize = events == null ? 0 : events.size();
      storageLimit *= 5;
      List<Long> eventIds = this.agendaEventStorage.getEventIds(eventFilter);
      events = getEventsList(eventIds, eventFilter.getStart(), eventFilter.getEnd(), userTimeZone, false, storageLimit);
    } while (events.size() > initialSize && events.size() < eventFilter.getLimit());
    return getMaxEndDate(events);
  }

  private ZonedDateTime getMaxEndDate(List<Event> events) {
    if (events != null && !events.isEmpty()) {
      Event eventWithMaxDate = events.stream().max((event1, event2) -> event1.getEnd().compareTo(event2.getEnd())).orElse(null);
      if (eventWithMaxDate != null) {
        return eventWithMaxDate.getEnd();
      }
    }
    return null;
  }

  private List<Event> getEventsList(List<Long> eventIds,
                                    ZonedDateTime startMinusADay,
                                    ZonedDateTime endPlusADay,
                                    ZoneId timeZone,
                                    boolean ignoreComputeOccurrences,
                                    int limit) {
    List<Event> events = eventIds.stream().map(this::getEventById).collect(Collectors.toList());
    events.forEach(event -> {
      if (event.getRecurrence() == null || event.getTimeZoneId() == null) {
        // Adjust event for recurrent events after computing
        // List of occurrences
        adjustEventDatesForRead(event, timeZone);
      } else {
        // Adjust recurrent event date with original timeZone
        adjustEventDatesForRead(event, event.getTimeZoneId());
      }
    });
    return computeRecurrentEvents(events, startMinusADay, endPlusADay, timeZone, ignoreComputeOccurrences, limit);
  }

  private List<Event> computeEventsProperties(List<Long> eventIds,
                                              ZonedDateTime start,
                                              ZonedDateTime end,
                                              ZoneId timeZone,
                                              boolean ignoreComputeOccurrences,
                                              int limit,
                                              Identity userIdentity,
                                              ZonedDateTime startMinusADay,
                                              ZonedDateTime endPlusADay,
                                              Map<Long, EventAttendeeList> attendeesByEventId) {
    if (eventIds == null || eventIds.isEmpty()) {
      return Collections.emptyList();
    }
    List<Event> events = getEventsList(eventIds, startMinusADay, endPlusADay, timeZone, ignoreComputeOccurrences, limit);
    if (start != null && (end != null || limit > 0)) {
      events = filterEvents(events, start, end, limit);
    }
    computeEventsAcl(events, userIdentity, attendeesByEventId);
    return events;
  }

  /**
   * Sets each event's permissions for the reader, and masks the private events
   * of the calendars the reader sees only through a <b>view</b> share
   * (EXO-90357); an edit share (EXO-90378) reads the calendar in full. The
   * access is decided once per parent event, like the permissions, and only
   * an event of a shared calendar pays the calendar check: the reader's share
   * levels are one cache hit for the whole listing.
   *
   * @param events the events read, copies of the cached ones
   * @param userIdentity the reader
   * @param attendeesByEventId filled with the attendees of the events that are
   *          not masked, read once for all the events
   */
  private void computeEventsAcl(List<Event> events,
                                Identity userIdentity,
                                Map<Long, EventAttendeeList> attendeesByEventId) {
    long userIdentityId = Long.parseLong(userIdentity.getId());
    Map<Long, EventPermission> eventPermissionsMap = new HashMap<>();
    Map<Long, EventAccess> eventAccessMap = new HashMap<>();
    Map<Long, CalendarShareLevel> shareLevels = calendarShareAccess.levelsOf(userIdentityId);
    // The series of a stored date is read too: the move right is decided on it
    List<Long> readIds = events.stream()
                               .flatMap(event -> Stream.of(getEventIdOrParentId(event), event.getParentId()))
                               .filter(id -> id > 0)
                               .distinct()
                               .toList();
    Map<Long, EventAttendeeList> readAttendees = attendeeService.getEventAttendeesByEventIds(readIds);
    // An event the read returned no rows for has no attendee
    LongPredicate isInvitee = id -> Utils.isEventAttendee(identityManager,
                                                          spaceService,
                                                          userIdentityId,
                                                          readAttendees.getOrDefault(id,
                                                                                     EventAttendeeList.EMPTY_ATTENDEE_LIST));
    events.forEach(event -> {
      long eventId = getEventIdOrParentId(event);
      EventPermission permission = eventPermissionsMap.get(eventId);
      if (permission == null) {
        boolean isEventAttendee = isInvitee.test(eventId);
        permission = permissionOf(event, userIdentityId, isEventAttendee, isInvitee);
        eventPermissionsMap.put(eventId, permission);
        CalendarShareLevel level = shareLevels.get(event.getCalendarId());
        boolean sharedOnly = level != null
            && !isEventAttendee
            && !canAccessCalendarOf(event, userIdentityId);
        eventAccessMap.put(eventId, sharedOnly ? accessOf(level) : EventAccess.FULL);
      }
      event.setAcl(permission);
      maskForAccess(event, eventAccessMap.get(eventId));
      EventAttendeeList eventAttendees = readAttendees.get(eventId);
      if (!event.isMasked() && eventAttendees != null) {
        attendeesByEventId.put(eventId, eventAttendees);
      }
    });
  }

  /**
   * Masks a search hit the reader sees only through a share, when the stored
   * event is private (EXO-90357): the index carries the words that matched,
   * and the hit is the one place those words would leave through. Read
   * through the same access primitive as every other path; only a hit of a
   * shared calendar pays the stored read.
   *
   * @param result the hit as the index answered it
   * @param sharedCalendarIds the calendars shared with the reader
   * @param userIdentityId identity identifier of the reader
   * @param isInvitee whether the reader is invited to an event, by its id
   * @return the same hit, masked when it must be
   */
  private EventSearchResult maskSearchResult(EventSearchResult result,
                                             List<Long> sharedCalendarIds,
                                             long userIdentityId,
                                             LongPredicate isInvitee) {
    if (result == null || !sharedCalendarIds.contains(result.getCalendarId())) {
      return result;
    }
    Event stored = agendaEventStorage.getEventById(result.getId());
    if (stored == null) {
      return result;
    }
    result.setVisibility(stored.getVisibility());
    if (maskForAccess(result, getEventAccess(stored, userIdentityId, isInvitee)).isMasked()) {
      result.setExcerpts(Collections.emptyList());
    }
    return result;
  }

  /**
   * Whether the reader may see the calendar of an event by their own right —
   * their calendar, or a space they belong to.
   *
   * @param event the event
   * @param userIdentityId identity identifier of the reader
   * @return true when they may
   */
  private boolean canAccessCalendarOf(Event event, long userIdentityId) {
    Calendar calendar = agendaCalendarService.getCalendarById(event.getCalendarId());
    return calendar != null && !calendar.isDeleted()
        && Utils.canAccessCalendar(identityManager, spaceService, calendar.getOwnerId(), userIdentityId);
  }

  private List<Event> filterEvents(List<Event> events, ZonedDateTime start, ZonedDateTime end, int limit) {
    events = events.stream()
                   .filter(event -> {
                     if ((end == null || event.getStart().isBefore(end))
                         && (event.getEnd() == null || event.getEnd().isAfter(start))) {
                       Calendar calendar = agendaCalendarService.getCalendarById(event.getCalendarId());
                       return calendar != null && !calendar.isDeleted();
                     }
                     return false;
                   })
                   .collect(Collectors.toList());
    sortEvents(events);
    if (limit > 0 && events.size() > limit) {
      events = events.subList(0, limit);
    }
    return events;
  }

  private List<Long> getUserCalenders(Identity userIdentity) throws Exception {
    List<Long> calenderIds = this.agendaEventStorage.getUserEventCalenderIds(Long.parseLong(userIdentity.getId()));
    calenderIds.addAll(this.agendaCalendarService.getCalendars(0,
                                                               this.agendaCalendarService.countCalendars(userIdentity.getRemoteId()),
                                                               userIdentity.getRemoteId())
                                                 .stream()
                                                 .map(Calendar::getId)
                                                 .toList());
    return filterUserCalenders(calenderIds);
  }

  private List<Long> filterUserCalenders(List<Long> calendersIds) {
    return calendersIds.stream().distinct().filter(id -> {
      Calendar calendar = agendaCalendarService.getCalendarById(id);
      return calendar != null && !calendar.isDeleted();
    }).collect(Collectors.toList());
  }

  /**
   * Checks that a user may file an event into a calendar. Keeping the event in
   * its current calendar needs nothing more than the right to update the event,
   * which the caller has already checked. Moving it to another calendar
   * additionally requires the right to create events in that target calendar,
   * derived from the stored calendar row and never from the request: being
   * allowed to update an event must not grant filing it into a calendar where
   * the user can't add events, such as a space where they aren't a redactor or
   * another user's personal calendar. Both update paths go through this
   * method: {@code updateEvent} and the {@code calendarId} field of
   * {@code updateEventFields}. An exceptional occurrence created through
   * {@code createEvent} is checked by {@link #checkCanCreateEvent} first,
   * which asks the creation right and the move right only when that occurrence
   * is filed into a calendar other than its series' (EXO-90382, EXO-90149);
   * one of the series' dates is then saved as an update of its row, which
   * comes through this method too.
   *
   * @param storedEvent the event as it is stored, carrying the calendar it is
   *          currently filed in
   * @param targetCalendar the stored calendar the event is filed into, already
   *          checked to exist
   * @param userIdentityId the {@link Identity} identifier of the user moving the
   *          event
   * @throws IllegalAccessException when the calendar changes and the user can't
   *           create events in the target calendar, or their only right over
   *           the event is an edit share on the calendar it leaves, or being
   *           one of its attendees without managing its calendar (EXO-90149)
   */
  private void checkCanMoveEvent(Event storedEvent,
                                 Calendar targetCalendar,
                                 long userIdentityId) throws IllegalAccessException {
    if (storedEvent.getCalendarId() == targetCalendar.getId()) {
      return;
    }
    // A colleague who edits the calendar through a share (EXO-90378) may write
    // its events where they are and nowhere else: the event is the owner's,
    // and taking it out of their calendar - into the editor's own, or anywhere
    // they may create - would remove it from the calendar its owner shared.
    // That holds whether their right over this event is the share or an
    // attendee right, which an editor can put themselves in the way of; only
    // the calendar's owner and the event's creator move it. Asked before the
    // target check, which such a move would often pass.
    EventWriteRight right = writeRightOf(storedEvent, userIdentityId);
    if (right == EventWriteRight.SHARE_EDITOR
        || (right == EventWriteRight.ATTENDEE && isSharedForEdit(storedEvent.getCalendarId(), userIdentityId))) {
      throw new IllegalAccessException("User '" + userIdentityId + "' edits calendar " + storedEvent.getCalendarId()
          + " through a share and can't move event " + storedEvent.getId() + " out of it");
    }
    // Likewise "attendees can modify the event" lets an attendee change the
    // event, not take it away from everyone reading its calendar (EXO-90149).
    // The refusal names the right that is missing rather than the right the
    // user holds: an occurrence is answered on its series, so whoever is
    // refused here may well be its creator — a share editor who amended one
    // date is — and a message naming them an attendee would send a reader of
    // the log looking for the wrong thing.
    if (!canMoveWith(right, storedEvent, userIdentityId)) {
      throw new IllegalAccessException("User '" + userIdentityId + "' doesn't hold the move right on event "
          + storedEvent.getId() + " (its creator, or a manager of its calendar) and can't move it out of calendar "
          + storedEvent.getCalendarId());
    }
    if (!canCreateEvent(targetCalendar, userIdentityId)) {
      throw new IllegalAccessException("User '" + userIdentityId + "' can't move event " + storedEvent.getId() + " to calendar "
          + targetCalendar.getId());
    }
  }

  /**
   * Checks that a user may create an event, and is the one place that decides
   * it: {@code createEvent} asks nothing else.
   * <p>
   * An ordinary event — no parent — needs the right to add events to its
   * calendar, and nothing has changed for it.
   * <p>
   * An event carrying a parent is an <b>exceptional occurrence</b>: it replaces
   * the computed occurrence in the series for every reader, so it always
   * requires the right to update the series (EXO-90381), as editing that
   * occurrence in place would. Without that, anyone able to add events to their
   * own calendar could remove one date of any recurring event from the views of
   * its owner and attendees, knowing only its identifier.
   * <p>
   * That update right is also <b>enough</b>, as long as the occurrence stays in
   * the series' own calendar (EXO-90382). The reason is that an exceptional
   * occurrence is a <b>change to the series</b>, not a new entry in the
   * calendar it is filed into. eXo is the outlier in storing that change as a
   * separate row, and asking that row for a creation right excluded people who
   * may plainly change the whole series — an attendee the organiser allowed to
   * update the event, and a creator who is no longer a redactor of the space —
   * from changing one date of it. Those two are the whole population this
   * relaxes for, and it is worth naming who is <b>not</b> in it: an editor of a
   * calendar shared with them (EXO-90378). {@link #canCreateEvent} answers true
   * for an edit share exactly when {@code writeRightOf} answers
   * {@code SHARE_EDITOR}, so on the series' own calendar such an editor already
   * held both rights and the old rule never stopped them.
   * <p>
   * The protocol corroborates the <i>shape</i>, and only the shape. Stated as
   * the connector's code has it rather than as its prose reads: an override
   * adopts the series' UID — {@code CaldavPushService.adoptOrMintUid} is keyed
   * on the parent's identifier, not the occurrence's — and the address is
   * {@code <collection>/<uid>.ics} with no occurrence component
   * ({@code objectHref}), so nothing ever allocates a second address for an
   * override. Two things are <b>not</b> true and are recorded here so the next
   * reader does not lean on them: the server is not "never asked for a create"
   * (the first push of a series the user has no copy of yet mints a UID and
   * creates the object under {@code If-None-Match: *}); and {@code IcsMerger}'s
   * "pushing an override replaces only the override for that instance"
   * describes a branch the shipped push does not take, since the sole call site
   * passes {@code occurrence = false}. Neither affects this rule: every
   * outbound write goes into the pushing user's <b>own</b> account, under their
   * own credentials, into their own collection, so there is no remote
   * counterpart of {@link #canCreateEvent} for this relaxation to bypass. The
   * rule stands on the eXo-side reason above; CalDAV is corroboration, not the
   * justification.
   * <p>
   * Filing the occurrence into <b>another</b> calendar is a different act: that
   * is a creation there, and it takes that date out of the series' calendar
   * for every reader, which is a move. So it needs both what
   * {@link #checkCanMoveEvent} asks of a move: the creation right on the
   * target, and the move right on the series (EXO-90149) — an attendee who
   * doesn't manage the series' calendar and a share editor are refused here as
   * they are there.
   * <p>
   * The <b>bound</b> this leaves, stated rather than left to be re-derived: one
   * row per date the series' rule generates, in the series' own calendar, for
   * as long as that rule runs — which for a series with no overall end is
   * unbounded in absolute terms, since the window handed to
   * {@link #seriesHasOccurrence} is explicit and never falls back on
   * {@code Utils.getOccurrences}' five-year cap. Each such row carries the
   * payload's own summary and times, stored verbatim, and takes its date out of
   * the series in exchange. That is the cardinality the feature itself has — a
   * user edits each date, over time — and it is inside the grant the organiser
   * made; revoking it is the organiser unticking
   * {@code allowAttendeeToUpdate}.
   * <p>
   * What the payload <b>is</b> decides that, not merely what it points at. The
   * relaxed branch is entered only by a real exceptional occurrence of a real
   * series — see {@link #isExceptionalOccurrenceOf}. Carrying a parent is not
   * enough: {@code parentId} comes from the client, nothing else in
   * {@code createEvent} requires the payload to be an occurrence, and a payload
   * that is not one keeps its own recurrence and is stored as an ordinary
   * event. Without that guard, naming any updatable event as parent would file
   * an arbitrary event — a whole new series, with its own summary and dates —
   * into the calendar that event happens to live in, which for an attendee
   * allowed to update it is a calendar they may not write to at all. Such a
   * payload falls through to the creation right, as it always did.
   * <p>
   * Two further things about that payload decide it, both client-controlled
   * like the parent. The occurrence identifier must name
   * a date the series <b>has</b>, not merely be non-null — otherwise the same
   * caller posts any event at any date, and the row is purely additive because
   * it replaces no computed date in exchange. And the series must not
   * <b>already</b> carry an exceptional occurrence for that date — otherwise
   * the branch is re-entered for the same date as often as the caller likes,
   * and nothing else on this path deduplicates. Both are conditions on taking
   * the shortcut, not new refusals: a payload failing either one is asked for
   * the creation right, and a caller who holds it is unaffected.
   *
   * @param event the event to create, as the client sent it
   * @param parentEvent the stored recurring event the occurrence belongs to, or
   *          null when the created event has no parent
   * @param calendar the stored calendar the event is filed into, already
   *          checked to exist
   * @param userIdentityId the {@link Identity} identifier of the user creating
   *          the event
   * @throws IllegalAccessException when the event has a parent the user can't
   *           update, or files an occurrence of it into another calendar
   *           without the move right on the series (EXO-90149), or when the
   *           user can't add events to the calendar and the event is not a
   *           first amendment of one of its series' own dates, staying in that
   *           series' calendar
   */
  private void checkCanCreateEvent(Event event,
                                   Event parentEvent,
                                   Calendar calendar,
                                   long userIdentityId) throws IllegalAccessException {
    if (parentEvent != null) {
      if (!canUpdateEvent(parentEvent, userIdentityId)) {
        throw new IllegalAccessException("User '" + userIdentityId + "' can't create an occurrence of event "
            + parentEvent.getId());
      }
      if (parentEvent.getCalendarId() == calendar.getId() && isExceptionalOccurrenceOf(event, parentEvent)
          && !hasExceptionalOccurrence(parentEvent, event.getOccurrence().getId())) {
        return;
      }
      // Filed elsewhere, the occurrence takes its date out of the series'
      // calendar for every reader: that is a move, and needs the move right
      // (EXO-90149), which neither an attendee nor a share editor holds
      if (parentEvent.getCalendarId() != calendar.getId()
          && !canMoveWith(writeRightOf(parentEvent, userIdentityId), parentEvent, userIdentityId)) {
        throw new IllegalAccessException("User '" + userIdentityId + "' can't move an occurrence of event "
            + parentEvent.getId() + " out of calendar " + parentEvent.getCalendarId());
      }
    }
    if (!canCreateEvent(calendar, userIdentityId)) {
      throw new IllegalAccessException("User '" + userIdentityId + "' can't create an event in calendar " + calendar.getTitle());
    }
  }

  /**
   * Whether a payload handed to {@code createEvent} really is an exceptional
   * occurrence of the stored event it names as parent, which is the only thing
   * {@link #checkCanCreateEvent} relaxes the creation right for.
   * <p>
   * All three parts are load-bearing and none is checked anywhere else on the
   * create path. The payload must carry an <b>occurrence identifier</b> — the
   * date it replaces; without one {@code createEvent} keeps the payload's own
   * recurrence ({@code if (occurrence != null && occurrence.getId() != null)
   * event.setRecurrence(null)}) and stores an ordinary event, so an
   * occurrence-less payload naming a parent is a new event, not an amendment
   * of one. The parent must be a <b>series</b>: there is no such thing as one
   * date of a non-repeating event, which is why
   * {@code createEventExceptionalOccurrence} refuses that parent outright. And
   * that identifier must name a date the series <b>actually has</b> — see
   * {@link #seriesHasOccurrence}.
   * <p>
   * That third part is what makes the relaxation mean what it says. The other
   * two are satisfied by the payload's shape alone, and the identifier is
   * client-controlled like the parent: without it, an attendee the organiser
   * allowed to update a series filed in the organiser's own calendar could
   * post any event at all — any summary, any date, any number of times — by
   * naming that series as parent and any instant as the occurrence it amends.
   * Nothing downstream would have caught it: {@code createEvent} stores the
   * payload's own start and end verbatim rather than deriving them from the
   * identifier as {@code createEventExceptionalOccurrence} does, and a row
   * whose identifier falls outside the series is purely <b>additive</b> —
   * {@code AgendaEvent.getExceptionalOccurenceIdsByPeriod} matches it on a
   * window it is not in, so {@code filterExceptionalEvents} removes nothing in
   * exchange, while {@link #inheritSeriesAttendees} puts every invitee of the
   * series on it.
   *
   * @param event the event to create, as the client sent it
   * @param parentEvent the stored event it names as parent, never null here
   * @return true when the payload amends one date of that series
   */
  private boolean isExceptionalOccurrenceOf(Event event, Event parentEvent) {
    return isAmendmentOfADateOf(event, parentEvent)
        && seriesHasOccurrence(parentEvent, event.getOccurrence().getId());
  }

  /**
   * Whether a payload is shaped like an amendment of one date of the stored
   * event it names as parent: the parent is a <b>series</b>, and the payload
   * carries an <b>occurrence identifier</b>.
   * <p>
   * Split out of {@link #isExceptionalOccurrenceOf} so that the two questions
   * asked of such a payload stay separable. This one is about the payload and
   * its parent; {@link #seriesHasOccurrence} is about the <b>date</b>, and that
   * is the security-relevant half — it is what stops a client naming a date the
   * series does not have. {@link #inheritSeriesAttendees} deliberately asks
   * only this one: a row that was created anyway, by a caller who holds the
   * creation right and whose identifier the date check could not resolve, must
   * still get the series' attendees, or it is exactly the orphan EXO-90408
   * exists to prevent — {@code filterExceptionalEvents} knows nothing of these
   * guards and still takes that date out of the series for every reader.
   * Sharing one predicate would have tied who gets invited to a permission
   * decision, in the direction that hurts.
   *
   * @param event the event to create, as the client sent it
   * @param parentEvent the stored event it names as parent, never null here
   * @return true when the payload is shaped like an amendment of one of its
   *         dates
   */
  private static boolean isAmendmentOfADateOf(Event event, Event parentEvent) {
    return parentEvent.getRecurrence() != null
        && event.getOccurrence() != null
        && event.getOccurrence().getId() != null;
  }

  /**
   * Whether a series really has an occurrence on the date an identifier names.
   * <p>
   * The series is expanded around that date. An identifier it computes is one
   * of its dates. Any other one — computed by the previous algorithm, on the
   * right date at another time of day, the case {@link #isSameOccurrenceDate}
   * names, which matching the instant alone would refuse —
   * must be matched by the occurrence list ({@code isSameOccurrenceDate}, how
   * {@code filterExceptionalEvents} takes computed occurrences out of the
   * series for a row) to computed occurrences of one date only: the date it
   * designates in the series' zone ({@code Utils#isSameSeriesDate}, how
   * {@link #hasExceptionalOccurrence} counts the one row a date may get).
   * Matched to none, the row would add a date the list still shows; matched to
   * a computed occurrence of another date as well, it would take two dates out
   * of the list while counting as the row of one. A computed identifier is
   * spared that second test: across a change of offset two dates of a daily
   * series can share a UTC day, and the list then matches each to both, a fault
   * of its rule the identifier the client sends does not make. The window is
   * the day before to the day after the date it designates, with the limit of
   * three {@link #getEventOccurrence} also expands with for a reader — enough
   * for every frequency the recurrence editor offers, since none of them
   * yields more than three occurrences over three days.
   * <p>
   * The range test {@code createEventExceptionalOccurrence} makes
   * ({@code overallStart - 1 day <= date <= overallEnd}) is deliberately not
   * reused: it admits any date inside the span — every Wednesday of a Monday
   * series, and every future date of a series with no end at all.
   * <p>
   * It <b>fails closed</b>: a rule this window cannot resolve — an hourly or
   * finer one, or one listing several hours, minutes or seconds, whose dates
   * share a day ({@code Utils#hasSeveralDatesADay}) — is asked for the
   * creation right rather than let through.
   * Such a rule is <b>not</b> only an import artefact, which is worth saying
   * because the shorter sentence invites the next reader to decide the case
   * cannot happen: {@code EventRecurrenceFrequency} carries {@code HOURLY},
   * {@code MINUTELY} and {@code SECONDLY}; the recurrence drawer does not offer
   * them, but a plain REST payload reaches them through
   * {@code RestEntityBuilder}, and {@code create_agenda_event} advertises them
   * to the model in {@code ai-tool-definitions.json}.
   * {@link #getEventOccurrence} expands with the same limit, so <i>reading</i>
   * one of those occurrences is already broken the same way; and
   * {@link #inheritSeriesAttendees} asks a different question, so such a row
   * still gets its attendees and is not left an orphan.
   *
   * @param parentEvent the stored series, its recurrence already known to be
   *          non-null
   * @param occurrenceId the date the payload claims to amend
   * @return true when the series has an occurrence on that date
   */
  private boolean seriesHasOccurrence(Event parentEvent, ZonedDateTime occurrenceId) {
    if (Utils.hasSeveralDatesADay(parentEvent.getRecurrence())) {
      return false;
    }
    LocalDate occurrenceDate = Utils.getSeriesDate(parentEvent, occurrenceId);
    List<ZonedDateTime> computedIds = Utils.getOccurrences(parentEvent, occurrenceDate.minusDays(1), occurrenceDate.plusDays(1), 3)
                                           .stream()
                                           .map(occurrence -> occurrence.getOccurrence().getId())
                                           .toList();
    if (computedIds.stream().anyMatch(id -> id.toEpochSecond() == occurrenceId.toEpochSecond())) {
      return true;
    }
    List<ZonedDateTime> listedWith = computedIds.stream().filter(id -> isSameOccurrenceDate(id, occurrenceId)).toList();
    return !listedWith.isEmpty() && listedWith.stream().allMatch(id -> Utils.isSameSeriesDate(parentEvent, id, occurrenceId));
  }

  /**
   * Whether the series already carries an exceptional occurrence for that
   * date.
   * <p>
   * The relaxation is the right to <b>amend one date</b> of a series, which is
   * a thing there is one of. Nothing on this path deduplicates — the unique
   * constraint the schema carries for it, {@code agenda-rdbms} changeset
   * {@code 1.0.0-10}, is on {@code (EVENT_ID, OCCURRENCE_ID)} and
   * {@code EVENT_ID} is the row's own primary key, so it constrains nothing —
   * and {@code saveEventExceptionalOccurrence} is the path that checks for an
   * existing row before making one. Without this, the relaxed branch could be
   * entered again and again for the same date, each call adding another row to
   * a calendar the caller may not write to. A caller who <b>does</b> hold the
   * creation right is unaffected: they fall through to it and
   * {@code createEvent} behaves exactly as it did.
   *
   * @param parentEvent the stored series
   * @param occurrenceId the date the payload claims to amend
   * @return true when an exceptional occurrence already exists for that date
   */
  private boolean hasExceptionalOccurrence(Event parentEvent, ZonedDateTime occurrenceId) {
    return agendaEventStorage.findExceptionalOccurrence(parentEvent, occurrenceId) != null;
  }

  /**
   * Applies one patched field to an event, without storing it. The caller has
   * already checked that the user may update the event; moving it to another
   * calendar ({@code calendarId}) additionally requires the right to create
   * events in that calendar, checked here before the field is applied.
   *
   * @param event the event to modify, still carrying its stored calendar
   * @param fieldName the name of the field to patch
   * @param fieldValue the new value of the field, as sent by the client
   * @param userIdentityId the {@link Identity} identifier of the user patching
   *          the event
   * @throws AgendaException when a date field is missing
   * @throws IllegalAccessException when the event is moved to a calendar in
   *           which the user can't create events
   */
  private void updateEventField(Event event, String fieldName, String fieldValue, long userIdentityId) throws AgendaException,
                                                                                                      IllegalAccessException {
    switch (fieldName) {
      case "calendarId":
        long calendarId = Long.parseLong(fieldValue);
        if (calendarId <= 0) {
          throw new IllegalArgumentException("Event calendar id must be positive");
        }
        Calendar calendar = agendaCalendarService.getCalendarById(calendarId);
        if (calendar == null) {
          throw new IllegalArgumentException("Event calendar with id " + calendarId + " wasn't found");
        }
        checkCanMoveEvent(event, calendar, userIdentityId);
        event.setCalendarId(calendarId);
        break;
      case "summary":
        event.setSummary(fieldValue);
        break;
      case "description":
        event.setDescription(fieldValue);
        break;
      case "location":
        event.setLocation(fieldValue);
        break;
      case "color":
        event.setColor(fieldValue);
        break;
      case "timeZoneId":
        if (StringUtils.isBlank(fieldValue)) {
          throw new IllegalArgumentException("Event timeZoneId is mandatory");
        }
        event.setTimeZoneId(ZoneId.of(fieldValue));
        break;
      case "start":
        if (StringUtils.isBlank(fieldValue)) {
          throw new AgendaException(AgendaExceptionType.EVENT_START_DATE_MANDATORY);
        }
        ZonedDateTime startDate = event.isAllDay() ? AgendaDateUtils.parseAllDayDateToZonedDateTime(fieldValue)
                                                   : AgendaDateUtils.parseEventTime(fieldValue, event.getTimeZoneId());
        event.setStart(startDate);
        break;
      case "end":
        if (StringUtils.isBlank(fieldValue)) {
          throw new AgendaException(AgendaExceptionType.EVENT_END_DATE_MANDATORY);
        }
        ZonedDateTime endDate = event.isAllDay() ? AgendaDateUtils.parseAllDayDateToZonedDateTime(fieldValue)
                                                 : AgendaDateUtils.parseEventTime(fieldValue, event.getTimeZoneId());
        event.setEnd(endDate);
        break;
      case "allDay":
        boolean allDay = Boolean.parseBoolean(fieldValue);
        event.setAllDay(allDay);
        break;
      case "availability":
        if (StringUtils.isBlank(fieldValue)) {
          event.setAvailability(EventAvailability.DEFAULT);
        } else {
          event.setAvailability(EventAvailability.valueOf(fieldValue.toUpperCase()));
        }
        break;
      case "visibility":
        if (StringUtils.isBlank(fieldValue)) {
          event.setVisibility(EventVisibility.DEFAULT);
        } else {
          event.setVisibility(EventVisibility.valueOf(fieldValue.toUpperCase()));
        }
        break;
      case "status":
        if (StringUtils.isBlank(fieldValue)) {
          event.setStatus(EventStatus.CONFIRMED);
        } else {
          event.setStatus(EventStatus.valueOf(fieldValue.toUpperCase()));
        }
        break;
      case "allowAttendeeToUpdate":
        // The creator's choice, as updateEvent keeps it: anyone else - an
        // editor of the calendar first - would otherwise grant attendees,
        // themselves included, a right over the event that owes nothing to
        // the calendar and outlives their own access to it
        if (event.getCreatorId() == userIdentityId) {
          event.setAllowAttendeeToUpdate(Boolean.parseBoolean(fieldValue));
        }
        break;
      case "allowAttendeeToInvite":
        if (event.getCreatorId() == userIdentityId) {
          event.setAllowAttendeeToInvite(Boolean.parseBoolean(fieldValue));
        }
        break;
      case "open":
        // The invariant (canBeOpen) is checked once, after the whole field set
        // is applied, so that a patch changing the calendar and the flag at
        // once is evaluated on the calendar it lands in
        event.setOpen(Boolean.parseBoolean(fieldValue));
        break;
      case CAPACITY_FIELD:
        // Checked against the open invariant and the Yes answers once the
        // whole field set is applied, for the same reason
        event.setCapacity(parseCapacity(fieldValue));
        break;
      default:
        throw new IllegalArgumentException("agenda.eventFieldNotSupported");
    }
  }

  private void adjustEventDatesForRead(Event event, ZoneId timeZone) {
    ZonedDateTime start = event.getStart();
    ZonedDateTime end = event.getEnd();

    ZoneId eventTimeZoneId = event.getTimeZoneId();
    if (timeZone == null) {
      if (eventTimeZoneId == null) {
        timeZone = ZoneOffset.UTC;
      } else {
        timeZone = eventTimeZoneId;
      }
    }

    if (start != null && end != null) {
      if (event.isAllDay()) {
        start = start.withZoneSameLocal(ZoneOffset.UTC)
                     .toLocalDate()
                     .atStartOfDay(timeZone);
        end = end.withZoneSameLocal(ZoneOffset.UTC)
                 .toLocalDate()
                 .atStartOfDay(timeZone)
                 .plusDays(1)
                 .minusSeconds(1);
      } else {
        start = start.withZoneSameInstant(timeZone);
        end = end.withZoneSameInstant(timeZone);
      }
      event.setStart(start);
      event.setEnd(end);
    }

    if (event.getStatus() == EventStatus.CONFIRMED) {
      EventRecurrence recurrence = event.getRecurrence();
      if (recurrence != null) {
        if (recurrence.getUntil() != null) {
          LocalDate recurrenceUntil = recurrence.getUntil();
          // end of until day in User TimeZone
          recurrenceUntil = LocalDate.of(recurrenceUntil.getYear(),
                                         recurrenceUntil.getMonthValue(),
                                         recurrenceUntil.getDayOfMonth());
          recurrence.setUntil(recurrenceUntil);
        }
        ZonedDateTime overallStart = recurrence.getOverallStart();
        ZonedDateTime overallEnd = recurrence.getOverallEnd();
        if (event.isAllDay()) {
          overallStart = overallStart.withZoneSameInstant(eventTimeZoneId)
                                     .toLocalDate()
                                     .atStartOfDay(timeZone);
          overallEnd = overallEnd == null ? null
                                          : overallEnd.withZoneSameInstant(eventTimeZoneId)
                                                      .toLocalDate()
                                                      .atStartOfDay(timeZone)
                                                      .plusDays(1)
                                                      .minusSeconds(1);
        } else {
          overallStart = overallStart.withZoneSameInstant(timeZone);
          overallEnd = overallEnd == null ? null
                                          : overallEnd.withZoneSameInstant(timeZone);
        }
        recurrence.setOverallStart(overallStart);
        recurrence.setOverallEnd(overallEnd);
      }
    }
  }

  private void adjustEventDatesForWrite(Event event) {
    ZonedDateTime start = event.getStart();
    ZonedDateTime end = event.getEnd();

    if (start != null && end != null) {
      if (event.isAllDay()) {
        start = start.toLocalDate().atStartOfDay(ZoneOffset.UTC);
        end = end.toLocalDate().atStartOfDay(ZoneOffset.UTC).plusDays(1).minusSeconds(1);
      } else {
        start = start.withZoneSameInstant(ZoneOffset.UTC);
        end = end.withZoneSameInstant(ZoneOffset.UTC);
      }
      event.setStart(start);
      event.setEnd(end);
    }
  }

  private List<Event> computeRecurrentEvents(List<Event> events,
                                             ZonedDateTime start,
                                             ZonedDateTime end,
                                             ZoneId userTimezone,
                                             boolean ignoreComputeOccurrences,
                                             int limit) {
    List<Event> computedEvents = new ArrayList<>();
    for (Event event : events) {
      if (ignoreComputeOccurrences || event.getRecurrence() == null || event.getStatus() != EventStatus.CONFIRMED) {
        computedEvents.add(event);
      } else {
        if (userTimezone == null) {
          userTimezone = ZoneOffset.UTC;
        }
        List<Event> occurrences = getEventOccurrencesInPeriod(event, start, end, userTimezone, limit);
        if (occurrences != null && !occurrences.isEmpty()) {
          computedEvents.addAll(occurrences);
        }
      }
    }
    return computedEvents;
  }

  private void sortEvents(List<Event> computedEvents) {
    computedEvents.sort((event1, event2) -> ObjectUtils.compare(event1.getStart(), event2.getStart()));
  }

  private List<Event> filterExceptionalEvents(Event recurrentEvent,
                                              List<Event> occurrences,
                                              ZonedDateTime start,
                                              ZonedDateTime end) {
    List<Long> exceptionalOccurenceEventIds = agendaEventStorage.getExceptionalOccurenceIdsByPeriod(recurrentEvent.getId(),
                                                                                                    start,
                                                                                                    end);
    List<Event> exceptionalEvents = exceptionalOccurenceEventIds == null
        || exceptionalOccurenceEventIds.isEmpty() ? Collections.emptyList()
                                                  : exceptionalOccurenceEventIds.stream()
                                                                                .map(this::getEventById)
                                                                                .collect(Collectors.toList());
    return occurrences.stream()
                      .filter(occurrence -> {
                        ZonedDateTime occurrenceId = occurrence.getOccurrence().getId();
                        return exceptionalEvents.stream()
                                                .noneMatch(exceptionalOccurence -> isSameOccurrenceDate(occurrenceId,
                                                                                                        exceptionalOccurence.getOccurrence()
                                                                                                                            .getId()));
                      })
                      .collect(Collectors.toList());
  }

  private long getEventIdOrParentId(Event event) {
    if (event != null) {
      if (event.getId() > 0) {
        return event.getId();
      } else if (event.getParentId() > 0) {
        return event.getParentId();
      }
    }
    return 0;
  }

  /**
   * The attendee rows of a series valid at one of its dates, by the range
   * {@link SeatRule#coversDate(EventAttendee, ZonedDateTime)} reads: a copy
   * onto the date never takes the answer of an attendee whose rows start later.
   *
   * @param seriesAttendees the series' rows
   * @param occurrenceId the date's occurrence id
   * @return the rows valid at the date
   */
  private List<EventAttendee> attendeesOfDate(EventAttendeeList seriesAttendees, ZonedDateTime occurrenceId) {
    return seriesAttendees.getEventAttendees()
                          .stream()
                          .filter(attendee -> SeatRule.coversDate(attendee, occurrenceId))
                          .collect(Collectors.toList());
  }

  private List<EventAttendee> cleanupAttendeeIds(List<EventAttendee> attendees) {
    if (attendees != null && !attendees.isEmpty()) {
      return attendees.stream().map(attendee -> {
        attendee = attendee.clone();
        attendee.setId(0);
        return attendee;
      }).collect(Collectors.toList());
    }
    return Collections.emptyList();
  }

  private List<EventConference> cleanupConferenceIds(List<EventConference> conferences) {
    if (conferences != null && !conferences.isEmpty()) {
      return conferences.stream().map(conference -> {
        conference = conference.clone();
        conference.setId(0);
        return conference;
      }).collect(Collectors.toList());
    }
    return Collections.emptyList();
  }

  private List<EventReminder> cleanupReminderIds(List<EventReminder> reminders) {
    if (reminders != null && !reminders.isEmpty()) {
      return reminders.stream().map(reminder -> {
        reminder = reminder.clone();
        reminder.setId(0);
        return reminder;
      }).collect(Collectors.toList());
    }
    return Collections.emptyList();
  }

  private ZonedDateTime getMinOptionStartDate(List<EventDateOption> dateOptions) {
    return dateOptions.stream()
                      .min((option1, option2) -> ObjectUtils.compare(option1.getStart(), option2.getStart()))
                      .map(EventDateOption::getStart)
                      .orElse(null);
  }

  private ZonedDateTime getMaxOptionEndDate(List<EventDateOption> dateOptions) {
    return dateOptions.stream()
                      .max((option1, option2) -> ObjectUtils.compare(option1.getEnd(), option2.getEnd()))
                      .map(EventDateOption::getEnd)
                      .orElse(null);
  }

  private void createOrUpdateEventProperties(Map<String, String> properties, Event event) {
    if (properties == null) {
      properties = new HashMap<>();
    }
    MetadataObject metadataObject = new MetadataObject(EVENT_METADATA_NAME, String.valueOf(event.getId()));
    List<MetadataItem> metadataItems =
        metadataService.getMetadataItemsByMetadataAndObject(EVENT_METADATA_KEY, metadataObject);
    if (CollectionUtils.isEmpty(metadataItems)) {
      try {
        metadataService.createMetadataItem(metadataObject, EVENT_METADATA_KEY, properties, event.getCreatorId());
      } catch (Exception e) {
        LOG.error("Failed to save metadata for eventId={}, creatorId={}, properties={}. Operation continues without metadata.",
                  event.getId(),
                  event.getCreatorId(),
                  properties,
                  e);
      }
    } else {
      MetadataItem metadataItem = metadataItems.getFirst();
      Map<String, String> existingProperties = metadataItem.getProperties() != null
          ? new HashMap<>(metadataItem.getProperties())
          : new HashMap<>();
      existingProperties.putAll(properties);
      metadataItem.setProperties(existingProperties);
      metadataService.updateMetadataItem(metadataItem, event.getModifierId());
    }
  }

}
