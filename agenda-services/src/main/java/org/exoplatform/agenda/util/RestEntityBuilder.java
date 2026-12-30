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
package org.exoplatform.agenda.util;

import java.time.*;
import java.util.Locale;

import org.apache.commons.lang3.StringUtils;

import org.exoplatform.agenda.constant.EventAccess;
import org.exoplatform.agenda.constant.ReminderPeriodType;
import org.exoplatform.agenda.exception.AgendaException;
import org.exoplatform.agenda.exception.AgendaExceptionType;
import org.exoplatform.agenda.model.*;
import org.exoplatform.agenda.rest.model.*;
import org.exoplatform.agenda.service.AgendaCalendarService;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.commons.utils.HTMLSanitizer;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.manager.IdentityManager;
import org.exoplatform.social.rest.entity.IdentityEntity;

import io.meeds.social.html.utils.HtmlUtils;

public class RestEntityBuilder {

  private static final String IDENTITIES_REST_PATH = "/v1/social/identities"; // NOSONAR

  private static final String IDENTITIES_EXPAND    = "all";

  /** Bundle key of the title shown for a masked event (EXO-90357). */
  private static final String MASKED_SUMMARY_KEY   = "agenda.busy";

  /** The title of a masked event when the bundle cannot be read. */
  private static final String MASKED_SUMMARY       = "Busy";

  private RestEntityBuilder() {
  }

  public static final Calendar toCalendar(CalendarEntity calendarEntity) {
    Calendar calendar = new Calendar(calendarEntity.getId(),
                                     Long.parseLong(calendarEntity.getOwner().getId()),
                                     calendarEntity.isSystem(),
                                     calendarEntity.getTitle(),
                                     calendarEntity.getDescription(),
                                     calendarEntity.getCreated(),
                                     calendarEntity.getUpdated(),
                                     calendarEntity.getColor(),
                                     calendarEntity.getAcl());
    calendar.setName(calendarEntity.getName());
    return calendar;
  }

  public static final CalendarEntity fromCalendar(IdentityManager identityManager, Calendar calendar) {
    CalendarEntity calendarEntity = new CalendarEntity(calendar.getId(),
                                                       getIdentityEntity(identityManager, calendar.getOwnerId()),
                                                       calendar.isSystem(),
                                                       calendar.getTitle(),
                                                       calendar.getDescription(),
                                                       calendar.getCreated(),
                                                       calendar.getUpdated(),
                                                       calendar.getColor(),
                                                       calendar.getAcl());
    calendarEntity.setName(calendar.getName());
    // Read-only for clients: toCalendar never copies it back, the stored row
    // decides (EXO-90278)
    calendarEntity.setSubscription(calendar.isSubscription());
    // Read-only too: computed for the viewer by the service (EXO-90357)
    calendarEntity.setSharedWithMe(calendar.isSharedWithMe());
    return calendarEntity;
  }

  public static final Event toEvent(EventEntity eventEntity) {
    EventRecurrenceEntity recurrenceEntity = eventEntity.getRecurrence();
    EventRecurrence recurrence = null;

    ZoneId eventZoneId = ZoneId.of(eventEntity.getTimeZoneId());

    if (recurrenceEntity != null) {
      ZonedDateTime untilDate = AgendaDateUtils.parseRFC3339ToZonedDateTime(recurrenceEntity.getUntil(),
                                                                            eventZoneId,
                                                                            false);
      // The last day of the series is the day of its last second in the zone
      // the client wrote it in, as a read writes it: the day it falls on in
      // UTC is the next one, west of UTC
      recurrence = new EventRecurrence(recurrenceEntity.getId(),
                                       untilDate == null ? null : untilDate.toLocalDate(),
                                       recurrenceEntity.getCount(),
                                       recurrenceEntity.getType(),
                                       recurrenceEntity.getFrequency(),
                                       recurrenceEntity.getInterval(),
                                       recurrenceEntity.getBySecond(),
                                       recurrenceEntity.getByMinute(),
                                       recurrenceEntity.getByHour(),
                                       recurrenceEntity.getByDay(),
                                       recurrenceEntity.getByMonthDay(),
                                       recurrenceEntity.getByYearDay(),
                                       recurrenceEntity.getByWeekNo(),
                                       recurrenceEntity.getByMonth(),
                                       recurrenceEntity.getBySetPos(),
                                       null,
                                       null);
    }
    EventOccurrenceEntity occurrenceEntity = eventEntity.getOccurrence();
    EventOccurrence occurrence = null;
    if (occurrenceEntity != null) {
      occurrence = new EventOccurrence(AgendaDateUtils.parseRFC3339ToZonedDateTime(occurrenceEntity.getId(), ZoneOffset.UTC));
    }

    ZonedDateTime startDate =
                            eventEntity.getStart() == null ? null
                                                           : eventEntity.isAllDay() ? AgendaDateUtils.parseAllDayDateToZonedDateTime(eventEntity.getStart())
                                                                                    : AgendaDateUtils.parseRFC3339ToZonedDateTime(eventEntity.getStart(),
                                                                                                                                  eventZoneId,
                                                                                                                                  false);
    ZonedDateTime endDate = eventEntity.getEnd() == null ? null
                                                         : eventEntity.isAllDay() ? AgendaDateUtils.parseAllDayDateToZonedDateTime(eventEntity.getEnd())
                                                                                  : AgendaDateUtils.parseRFC3339ToZonedDateTime(eventEntity.getEnd(),
                                                                                                                                eventZoneId,
                                                                                                                                false);
    return new Event(eventEntity.getId(),
                     eventEntity.getParent() == null ? 0l : eventEntity.getParent().getId(),
                     eventEntity.getCalendar() == null ? 0l : eventEntity.getCalendar().getId(),
                     eventEntity.getCreator() == null ? 0l : Long.parseLong(eventEntity.getCreator().getId()),
                     0l,
                     AgendaDateUtils.parseRFC3339ToZonedDateTime(eventEntity.getCreated(), ZoneOffset.UTC),
                     AgendaDateUtils.parseRFC3339ToZonedDateTime(eventEntity.getUpdated(), ZoneOffset.UTC),
                     eventEntity.getSummary(),
                     HTMLSanitizer.sanitize(eventEntity.getDescription()),
                     eventEntity.getLocation(),
                     eventEntity.getColor(),
                     eventZoneId,
                     startDate,
                     endDate,
                     eventEntity.isAllDay(),
                     eventEntity.getAvailability(),
                     eventEntity.getVisibility(),
                     eventEntity.getStatus(),
                     recurrence,
                     occurrence,
                     eventEntity.getAcl(),
                     eventEntity.isAllowAttendeeToUpdate(),
                     eventEntity.isAllowAttendeeToInvite(),
                     eventEntity.getParameters(),
                     false,
                     null,
                     eventEntity.getOpen(),
                     // null when the client did not state it, which keeps the
                     // stored limit; the reached date is the server's own
                     eventEntity.getCapacity(),
                     null);
  }

  public static EventDateOption toEventDateOption(EventDateOptionEntity dateOptionEntity, ZoneId userTimeZone) {
    ZonedDateTime startDate =
                            dateOptionEntity.isAllDay() ? AgendaDateUtils.parseAllDayDateToZonedDateTime(dateOptionEntity.getStart())
                                                        : AgendaDateUtils.parseRFC3339ToZonedDateTime(dateOptionEntity.getStart(),
                                                                                                      userTimeZone,
                                                                                                      false);
    ZonedDateTime endDate =
                          dateOptionEntity.isAllDay() ? AgendaDateUtils.parseAllDayDateToZonedDateTime(dateOptionEntity.getEnd())
                                                      : AgendaDateUtils.parseRFC3339ToZonedDateTime(dateOptionEntity.getEnd(),
                                                                                                    userTimeZone,
                                                                                                    false);

    return new EventDateOption(dateOptionEntity.getId(),
                               dateOptionEntity.getEventId(),
                               startDate,
                               endDate,
                               dateOptionEntity.isAllDay(),
                               false,
                               null);
  }

  public static EventReminder toEventReminder(long eventId, EventReminderEntity eventReminderEntity) {
    String beforePeriodTypeName = eventReminderEntity.getBeforePeriodType();
    ReminderPeriodType beforePeriodType = null;
    if (StringUtils.isNotBlank(beforePeriodTypeName)) {
      beforePeriodType = ReminderPeriodType.valueOf(beforePeriodTypeName.toUpperCase());
    }
    return new EventReminder(eventReminderEntity.getId(),
                             eventId,
                             0,
                             eventReminderEntity.getBefore(),
                             beforePeriodType);
  }

  public static EventAttendee toEventAttendee(IdentityManager identityManager,
                                              long eventId,
                                              EventAttendeeEntity attendeeEntity) throws AgendaException {
    long identityId = 0;
    IdentityEntity attendeeIdentityEntity = attendeeEntity.getIdentity();
    String providerId = attendeeIdentityEntity.getProviderId();
    String remoteId = attendeeIdentityEntity.getRemoteId();
    if (StringUtils.isNotBlank(providerId) && StringUtils.isNotBlank(remoteId)) {
      Identity identity = identityManager.getOrCreateIdentity(providerId, remoteId);
      identityId = Long.parseLong(identity.getId());
    } else if (StringUtils.isNotBlank(attendeeIdentityEntity.getId())) {
      identityId = Long.parseLong(attendeeIdentityEntity.getId());
    } else {
      throw new AgendaException(AgendaExceptionType.WRONG_EVENT_ATTENDEE_ID);
    }
    return new EventAttendee(attendeeEntity.getId(), eventId, identityId, attendeeEntity.getResponse());
  }

  public static final EventAttendeeEntity fromEventAttendee(IdentityManager identityManager, EventAttendee eventAttendee) {
    return new EventAttendeeEntity(eventAttendee.getId(),
                                   getIdentityEntity(identityManager, eventAttendee.getIdentityId()),
                                   eventAttendee.getResponse(),
                                   AgendaDateUtils.toRFC3339Date(eventAttendee.getResponseDate()));
  }

  public static EventDateOptionEntity fromEventDateOption(ZoneId userTimeZone, EventDateOption dateOption) {
    return new EventDateOptionEntity(dateOption.getId(),
                                     dateOption.getEventId(),
                                     AgendaDateUtils.toRFC3339Date(dateOption.getStart(),
                                                                   userTimeZone,
                                                                   dateOption.isAllDay()),
                                     AgendaDateUtils.toRFC3339Date(dateOption.getEnd(),
                                                                   userTimeZone,
                                                                   dateOption.isAllDay()),
                                     dateOption.isAllDay(),
                                     dateOption.isSelected(),
                                     dateOption.getVoters());
  }

  public static final EventReminderEntity fromEventReminder(EventReminder eventReminder) {
    return new EventReminderEntity(eventReminder.getId(),
                                   eventReminder.getBefore(),
                                   eventReminder.getBeforePeriodType() == null ? null
                                                                               : eventReminder.getBeforePeriodType().name());
  }

  public static final EventSearchResultEntity fromSearchEvent(AgendaCalendarService agendaCalendarService,
                                                              AgendaEventService agendaEventService,
                                                              IdentityManager identityManager,
                                                              EventSearchResult eventSearchResult,
                                                              ZoneId userTimeZone) {
    EventSearchResultEntity eventSearchResultEntity = (EventSearchResultEntity) fromEvent(agendaCalendarService,
                                                                                          agendaEventService,
                                                                                          identityManager,
                                                                                          eventSearchResult,
                                                                                          userTimeZone,
                                                                                          true);
    eventSearchResultEntity.setExcerpts(eventSearchResult.getExcerpts());
    eventSearchResultEntity.setMasked(eventSearchResult.isMasked());
    Event shownDate = eventSearchResult.getShownDate();
    if (shownDate != null && shownDate.getOccurrence() != null) {
      eventSearchResultEntity.setShownOccurrenceId(AgendaDateUtils.toRFC3339Date(shownDate.getOccurrence().getId()));
    }
    return eventSearchResultEntity;
  }

  public static final EventEntity fromEvent(AgendaCalendarService agendaCalendarService,
                                            AgendaEventService agendaEventService,
                                            IdentityManager identityManager,
                                            Event event,
                                            ZoneId userTimeZone) {
    return fromEvent(agendaCalendarService, agendaEventService, identityManager, event, userTimeZone, false);
  }

  private static final EventEntity fromEvent(AgendaCalendarService agendaCalendarService,
                                             AgendaEventService agendaEventService,
                                             IdentityManager identityManager,
                                             Event event,
                                             ZoneId userTimeZone,
                                             boolean isSearch) {
    EventRecurrence recurrence = event.getRecurrence();
    EventRecurrenceEntity recurrenceEntity = null;
    if (userTimeZone == null) {
      userTimeZone = ZoneOffset.UTC;
    }
    if (recurrence != null) {
      LocalDate until = recurrence.getUntil();
      String untilDateRFC3339 = until == null ? null
                                              : AgendaDateUtils.toRFC3339Date(until.plusDays(1)
                                                                                   .atStartOfDay(userTimeZone)
                                                                                   .minusSeconds(1));
      recurrenceEntity = new EventRecurrenceEntity(recurrence.getId(),
                                                   untilDateRFC3339,
                                                   recurrence.getCount(),
                                                   recurrence.getType(),
                                                   recurrence.getFrequency(),
                                                   recurrence.getInterval(),
                                                   recurrence.getRrule(),
                                                   recurrence.getBySecond(),
                                                   recurrence.getByMinute(),
                                                   recurrence.getByHour(),
                                                   recurrence.getByDay(),
                                                   recurrence.getByMonthDay(),
                                                   recurrence.getByYearDay(),
                                                   recurrence.getByWeekNo(),
                                                   recurrence.getByMonth(),
                                                   recurrence.getBySetPos());
    }
    EventOccurrence occurrence = event.getOccurrence();
    EventOccurrenceEntity occurrenceEntity = null;
    if (occurrence != null) {
      occurrenceEntity = new EventOccurrenceEntity(AgendaDateUtils.toRFC3339Date(occurrence.getId()), occurrence.isExceptional());
    }
    long parentId = event.getParentId();
    EventEntity parentEvent = null;
    if (parentId > 0 && parentId != event.getId()) {
      // The series is rendered for the same reader as its occurrence: a
      // colleague admitted through a share alone reads a private series as
      // busy time here too (EXO-90357)
      parentEvent = getEventEntity(agendaCalendarService, agendaEventService, identityManager, parentId, userTimeZone, event.getAccess());
    }

    // A search hit is built from the index, which does not carry the flag: it
    // stays null there ("unknown"), deliberately not collapsed to false
    Boolean open = effectiveOpen(parentEvent, event);
    if (isSearch) {
      return new EventSearchResultEntity(event.getId(),
                                         parentEvent,
                                         null,
                                         0l,
                                         null,
                                         getCalendarEntity(agendaCalendarService, identityManager, event.getCalendarId()),
                                         getIdentityEntity(identityManager, event.getCreatorId()),
                                         getModifierEntity(identityManager, event),
                                         AgendaDateUtils.toRFC3339Date(event.getCreated()),
                                         AgendaDateUtils.toRFC3339Date(event.getUpdated()),
                                         event.isMasked() ? maskedSummary() : event.getSummary(),
                                         HTMLSanitizer.sanitize(HtmlUtils.transform(event.getDescription(), null)),
                                         event.getLocation(),
                                         event.getColor(),
                                         null,
                                         AgendaDateUtils.toRFC3339Date(event.getStart(), userTimeZone, event.isAllDay()),
                                         AgendaDateUtils.toRFC3339Date(event.getEnd(), userTimeZone, event.isAllDay()),
                                         event.isAllDay(),
                                         event.getAvailability(),
                                         event.getVisibility(),
                                         event.getStatus(),
                                         ((EventSearchResult) event).isRecurrent() && recurrenceEntity == null ? getEventEntity(agendaCalendarService, agendaEventService, identityManager, event.getId(), userTimeZone, event.getAccess()).getRecurrence() : recurrenceEntity,
                                         occurrenceEntity,
                                         event.getAcl(),
                                         null,
                                         null,
                                         null,
                                         event.isAllowAttendeeToUpdate(),
                                         event.isAllowAttendeeToInvite(),
                                         null,
                                         false,
                                         open,
                                         null);
    } else {
      return new EventEntity(event.getId(),
                             parentEvent,
                             null,
                             0l,
                             null,
                             getCalendarEntity(agendaCalendarService, identityManager, event.getCalendarId()),
                             getIdentityEntity(identityManager, event.getCreatorId()),
                             getModifierEntity(identityManager, event),
                             AgendaDateUtils.toRFC3339Date(event.getCreated()),
                             AgendaDateUtils.toRFC3339Date(event.getUpdated()),
                             event.isMasked() ? maskedSummary() : event.getSummary(),
                             HTMLSanitizer.sanitize(HtmlUtils.transform(event.getDescription(), null)),
                             event.getLocation(),
                             event.getColor(),
                             userTimeZone.getId(),
                             AgendaDateUtils.toRFC3339Date(event.getStart(), userTimeZone, event.isAllDay()),
                             AgendaDateUtils.toRFC3339Date(event.getEnd(), userTimeZone, event.isAllDay()),
                             event.isAllDay(),
                             event.getAvailability(),
                             event.getVisibility(),
                             event.getStatus(),
                             recurrenceEntity,
                             occurrenceEntity,
                             event.getAcl(),
                             null,
                             null,
                             null,
                             null,
                             event.isAllowAttendeeToUpdate(),
                             event.isAllowAttendeeToInvite(),
                             null,
                             false,
                             event.isMasked(),
                             // never null on read
                             Boolean.TRUE.equals(open),
                             // the displayed date's pool: its own row's when
                             // stored, its series' for a computed occurrence;
                             // the counts are not computed here and stay 0
                             effectiveCapacity(parentEvent, event),
                             0,
                             0,
                             null);
    }
  }

  /**
   * The title a client shows for an event whose content is withheld from the
   * reader (EXO-90357): "Busy" in the reader's language, the same word the
   * published feed writes for a private event. Read once per entity, for the
   * signed-in user; a bundle that cannot be read leaves the bare word.
   *
   * @return the label
   */
  private static String maskedSummary() {
    try {
      return Utils.getResourceBundleLabel(Locale.of(Utils.getUserLanguage(RestUtils.getCurrentUser())), MASKED_SUMMARY_KEY);
    } catch (RuntimeException e) {
      return MASKED_SUMMARY;
    }
  }

  /**
   * What the open padlock reads as for one event. Since US06 the flag is a
   * property of each row, so an occurrence individually modified answers with
   * its own; a computed occurrence has no row and carries its parent's value
   * on the wire, so the client never has to look the parent up.
   * Package-private so that the rule can be pinned without the JAX-RS context
   * the rest of the entity building needs.
   *
   * @param parentEvent the parent entity already built for an occurrence,
   *          null for a standalone event or a search hit
   * @param event the event being put on the wire
   * @return the event&#39;s own flag as soon as it has a row of its own — a
   *         series, a standalone event, or an occurrence individually modified,
   *         which may carry a value of its own since US06; the parent&#39;s flag
   *         for a computed occurrence, which has no row and inherits everything
   *         from its series; may be null for a search hit, whose source carries
   *         no flag
   */
  static Boolean effectiveOpen(EventEntity parentEvent, Event event) {
    return event.getId() > 0 || parentEvent == null ? event.getOpen() : parentEvent.getOpen();
  }

  /**
   * The capacity limit an event reads as, by the same rule as
   * {@link #effectiveOpen}: each stored row is its own pool, and a computed
   * occurrence, which has no row, shows its series' limit. Never null, 0
   * meaning no limit.
   *
   * @param parentEvent the parent entity already built for an occurrence,
   *          null for a standalone event
   * @param event the event being put on the wire
   * @return the limit, 0 when none
   */
  static int effectiveCapacity(EventEntity parentEvent, Event event) {
    Integer capacity = event.getId() > 0 || parentEvent == null ? event.getCapacity() : parentEvent.getCapacity();
    return capacity == null ? 0 : capacity;
  }

  private static CalendarEntity getCalendarEntity(AgendaCalendarService agendaCalendarService,
                                                  IdentityManager identityManager,
                                                  long calendarId) {
    if (calendarId <= 0) {
      return null;
    }
    Calendar calendar = agendaCalendarService.getCalendarById(calendarId);
    return fromCalendar(identityManager, calendar);
  }

  /**
   * Renders an event read by identifier on behalf of another — the series of
   * an occurrence, the recurrence of a search hit — for the reader of that
   * other event. The read is the unchecked one, since the reader was already
   * admitted to the event this one is rendered from; what that admission
   * allows them to see of it is decided by the same rule as for the event
   * itself (EXO-90357): read through a share alone, a private series is busy
   * time.
   *
   * @param agendaCalendarService reads the calendar
   * @param agendaEventService reads the event
   * @param identityManager names the people
   * @param eventId technical identifier of the event to render
   * @param userTimeZone the reader's time zone
   * @param access how the reader may read the event this one is rendered
   *          from; null for a read on nobody's behalf, rendered as stored
   * @return the entity, or null for no such event
   */
  private static EventEntity getEventEntity(AgendaCalendarService agendaCalendarService,
                                            AgendaEventService agendaEventService,
                                            IdentityManager identityManager,
                                            long eventId,
                                            ZoneId userTimeZone,
                                            EventAccess access) {
    if (eventId <= 0) {
      return null;
    }
    Event event = agendaEventService.getEventById(eventId);
    if (event == null) {
      return null;
    }
    return fromEvent(agendaCalendarService, agendaEventService, identityManager, Utils.maskForAccess(event, access), userTimeZone);
  }

  /**
   * Who last changed an event, when that is not its creator (EXO-90378): the
   * line the details show so the owner of a shared calendar can see that a
   * colleague touched one of their events. Null when the modifier is the
   * creator, is not recorded, or cannot be resolved — a client then shows
   * nothing rather than a name it cannot word.
   * <p>
   * Stated limit: a change a colleague makes from their own CalDAV client
   * reaches eXo through the calendar owner's account sweep, and is recorded as
   * the owner's.
   *
   * @param identityManager the identity service
   * @param event the event, as stored
   * @return the modifier's identity entity, or null
   */
  private static IdentityEntity getModifierEntity(IdentityManager identityManager, Event event) {
    long modifierId = event.getModifierId();
    if (modifierId <= 0 || modifierId == event.getCreatorId()) {
      return null;
    }
    return getIdentityEntity(identityManager, modifierId);
  }

  private static IdentityEntity getIdentityEntity(IdentityManager identityManager, long ownerId) {
    Identity identity = getIdentity(identityManager, ownerId);
    if (identity == null) {
      return null;
    }
    return org.exoplatform.social.rest.api.EntityBuilder.buildEntityIdentity(identity, IDENTITIES_REST_PATH, IDENTITIES_EXPAND);
  }

  private static final Identity getIdentity(IdentityManager identityManager, long identityId) {
    return identityManager.getIdentity(String.valueOf(identityId));
  }

}
