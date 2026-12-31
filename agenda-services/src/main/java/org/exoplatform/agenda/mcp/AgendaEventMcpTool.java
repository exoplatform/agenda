/**
 * Copyright (C) 2025 eXo Platform SAS.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package org.exoplatform.agenda.mcp;

import static io.meeds.mcp.server.tool.util.SpaceToolUtils.toSpaceModel;
import static io.meeds.mcp.server.tool.util.UserToolUtils.toUserModel;
import static io.meeds.mcp.server.util.McpToolUtils.formatDate;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import org.exoplatform.agenda.constant.AgendaEventModificationType;
import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.constant.EventAvailability;
import org.exoplatform.agenda.constant.EventRecurrenceFrequency;
import org.exoplatform.agenda.constant.EventRecurrenceType;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.constant.EventVisibility;
import org.exoplatform.agenda.constant.ReminderPeriodType;
import org.exoplatform.agenda.exception.AgendaException;
import org.exoplatform.agenda.mcp.model.AgendaEventAttendeeModel;
import org.exoplatform.agenda.mcp.model.AgendaEventCollectionModel;
import org.exoplatform.agenda.mcp.model.AgendaEventModel;
import org.exoplatform.agenda.mcp.model.AttendeeConflictModel;
import org.exoplatform.agenda.mcp.model.AvailabilityModel;
import org.exoplatform.agenda.mcp.model.ConferenceModel;
import org.exoplatform.agenda.mcp.model.ConflictsModel;
import org.exoplatform.agenda.mcp.model.DatePollModel;
import org.exoplatform.agenda.mcp.model.DatePollOptionModel;
import org.exoplatform.agenda.mcp.model.ScheduleConflictEventModel;
import org.exoplatform.agenda.mcp.model.ScheduleConflictGroupModel;
import org.exoplatform.agenda.mcp.model.ScheduleConflictsModel;
import org.exoplatform.agenda.mcp.model.TimeBlockModel;
import org.exoplatform.agenda.model.AgendaEventModification;
import org.exoplatform.agenda.model.AgendaUserSettings;
import org.exoplatform.agenda.model.Calendar;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventAttendeeList;
import org.exoplatform.agenda.model.EventSeatCounts;
import org.exoplatform.agenda.model.EventConference;
import org.exoplatform.agenda.model.EventDateOption;
import org.exoplatform.agenda.model.EventFilter;
import org.exoplatform.agenda.model.EventPermission;
import org.exoplatform.agenda.model.EventRecurrence;
import org.exoplatform.agenda.model.EventReminder;
import org.exoplatform.agenda.model.EventReminderParameter;
import org.exoplatform.agenda.model.EventSearchResult;
import org.exoplatform.agenda.model.ScheduleConflict;
import org.exoplatform.agenda.model.ScheduleConflictEvent;
import org.exoplatform.agenda.model.ScheduleConflicts;
import org.exoplatform.agenda.model.AgendaEventSearchFilter;
import org.exoplatform.agenda.model.AvailabilityConflicts;
import org.exoplatform.agenda.model.TimeBlock;
import org.exoplatform.agenda.model.UserAvailability;
import org.exoplatform.agenda.plugin.AgendaEventAclPlugin;
import org.exoplatform.agenda.plugin.AgendaEventPermanentLinkPlugin;
import org.exoplatform.agenda.plugin.AgendaGuestUserIdentityProvider;
import org.exoplatform.agenda.service.AgendaAvailabilityService;
import org.exoplatform.agenda.service.AgendaCalendarService;
import org.exoplatform.agenda.service.AgendaEventAttendeeService;
import org.exoplatform.agenda.service.AgendaEventConferenceService;
import org.exoplatform.agenda.service.AgendaEventDatePollService;
import org.exoplatform.agenda.service.AgendaEventReminderService;
import org.exoplatform.agenda.service.AgendaRemoteEventService;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.agenda.service.AgendaScheduleConflictService;
import org.exoplatform.agenda.service.AgendaUserSettingsService;
import org.exoplatform.agenda.util.AgendaDateUtils;
import org.exoplatform.agenda.util.CalendarFeedIcsWriter;
import org.exoplatform.agenda.util.ChangeNotice;
import org.exoplatform.agenda.util.NotificationUtils;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.commons.exception.ObjectNotFoundException;
import org.exoplatform.commons.utils.CommonsUtils;
import org.exoplatform.commons.utils.ListAccess;
import org.exoplatform.portal.config.UserACL;
import org.exoplatform.portal.config.UserPortalConfigService;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.manager.IdentityManager;
import org.exoplatform.social.core.profileproperty.ProfilePropertyService;
import org.exoplatform.social.core.space.SpaceUtils;
import org.exoplatform.social.core.space.model.Space;
import org.exoplatform.social.core.space.spi.SpaceService;

import io.meeds.mcp.server.model.ActingIdentity;
import io.meeds.mcp.server.plugin.McpToolPlugin;
import io.meeds.mcp.server.tool.model.SpaceModel;
import io.meeds.mcp.server.tool.model.UserModel;
import io.meeds.mcp.server.util.McpToolUtils;
import io.meeds.portal.permlink.model.PermanentLinkObject;
import io.meeds.portal.permlink.service.PermanentLinkService;
import io.meeds.social.space.plugin.SpaceAclPlugin;
import io.meeds.social.translation.service.TranslationService;

import lombok.SneakyThrows;

@Service
@Profile("mcp-server")
public class AgendaEventMcpTool implements McpToolPlugin {

  private static final String                MSG_USER_NOT_ALLOWED_TO_ACCESS_SPACE =
                                                                                  "User isn't allowed to access the space with id %s";

  private static final String                MSG_NOT_SCOPE_SPACE_MEMBER           =
                                                                                  "User '%s' isn't a member of the space this call is limited to";

  private static final String                MSG_NOT_SCOPE_SPACE                  =
                                                                                  "Space with id %s isn't the space this call is limited to";

  private static final String                MSG_NOT_SPACE_MEMBER                 =
                                                                                  "User '%s' isn't a member of the space with id %s, so their availability isn't read for it";

  private static final String                MSG_AVAILABILITY_SPACE_NOT_FOUND     =
                                                                                  "Space with id %s doesn't exist";

  private static final String                MSG_SCOPE_UNREADABLE                 =
                                                                                  "The space this call is limited to can't be read, so it can't name a user or a space";

  private static final String                MSG_USER_NOT_ALLOWED_TO_CREATE_EVENT =
                                                                                  "User isn't allowed to create events in space with id %s";

  private static final String                MSG_USER_NOT_ALLOWED_TO_ACCESS_EVENT =
                                                                                  "User isn't allowed to access event with id %s";

  private static final String                MSG_PARAMETER_EVENT_ID_MANDATORY     = "Parameter 'event_id' is mandatory";

  private static final String                MSG_PARAMETER_ATTENDEE_IS_MANDATORY  = "Parameter 'attendee_usernames' is mandatory";

  private static final String                MSG_PARAMETER_WINDOW_MANDATORY       =
                                                                                  "Parameters 'start' and 'end' are mandatory";

  /**
   * The only clash status the report can carry. The event query behind
   * free/busy filters on CONFIRMED events, so a TENTATIVE one is never read
   * and "tentative" could never be reported.
   */
  private static final String                CONFLICT_STATUS_BUSY                 = "busy";

  private static final String                MSG_USER_NOT_ALLOWED_TO_UPDATE       =
                                                                            "User isn't allowed to update the event with id %s";

  private static final String                MSG_NO_SUCH_DATE                     =
                                                                  "Event with id %s has no date on %s: nothing was cancelled. Read its dates first";

  private static final String                MSG_NO_DATE_TO_CANCEL                =
                                                                          "Nothing was changed: no date was given, and only one date of a repeated meeting is cancelled this way. A whole meeting is cancelled for everybody by deleting it, which the user has to approve";

  private static final String                MSG_NOT_ALLOWED_TO_CANCEL            =
                                                                              "Nothing was changed: the user may not edit this meeting, so they can't cancel it. If they are invited, they can only decline it for themselves; declining from one date of a series on also declines every later date";

  private static final String                MSG_DATE_POLL_NOT_MOVED              =
                                                                         "Event with id %s is a date poll, which can't be moved here: its proposed dates are changed in the agenda. Nothing was changed, and no vote is lost";

  private static final String                MSG_DATES_LOST                       =
                                                                "Event with id %s: this change would delete %s date(s) of the series that were changed or answered on their own: %s. Nothing was changed. Tell the user which dates would be lost and wait for their answer; call again with accept_lost_dates true only if they accept";

  private static final ZoneOffset            TIMEZONE                             = ZoneOffset.UTC;

  private static final int                   MAX_LIMIT                            = 100;

  private static final int                   BUSY_QUERY_LIMIT                     = 500;

  private final SpaceService                 spaceService;

  private final IdentityManager              identityManager;

  private final AgendaCalendarService        agendaCalendarService;

  private final AgendaEventService           agendaEventService;

  private final AgendaAvailabilityService    agendaAvailabilityService;

  private final AgendaScheduleConflictService agendaScheduleConflictService;

  private final AgendaEventAttendeeService   agendaEventAttendeeService;

  private final AgendaEventConferenceService agendaEventConferenceService;

  private final AgendaEventDatePollService   agendaEventDatePollService;

  private final AgendaEventReminderService   agendaEventReminderService;

  private final AgendaRemoteEventService     agendaRemoteEventService;

  private final AgendaUserSettingsService    agendaUserSettingsService;

  private final ProfilePropertyService       profilePropertyService;

  private final UserACL                      userAcl;

  private final TranslationService           translationService;

  private final PermanentLinkService         permanentLinkService;

  private final UserPortalConfigService      portalConfigService;

  private final AgendaMeetingZone            meetingZone;

  @Autowired
  public AgendaEventMcpTool(AgendaCalendarService agendaCalendarService, // NOSONAR
                            AgendaEventService agendaEventService,
                            AgendaAvailabilityService agendaAvailabilityService,
                            AgendaScheduleConflictService agendaScheduleConflictService,
                            AgendaEventConferenceService agendaEventConferenceService,
                            AgendaEventAttendeeService agendaEventAttendeeService,
                            AgendaEventDatePollService agendaEventDatePollService,
                            AgendaEventReminderService agendaEventReminderService,
                            AgendaRemoteEventService agendaRemoteEventService,
                            AgendaUserSettingsService agendaUserSettingsService,
                            UserPortalConfigService portalConfigService,
                            ProfilePropertyService profilePropertyService,
                            PermanentLinkService permanentLinkService,
                            TranslationService translationService,
                            IdentityManager identityManager,
                            SpaceService spaceService,
                            UserACL userAcl,
                            AgendaMeetingZone meetingZone) {
    this.agendaEventService = agendaEventService;
    this.agendaAvailabilityService = agendaAvailabilityService;
    this.agendaScheduleConflictService = agendaScheduleConflictService;
    this.agendaEventAttendeeService = agendaEventAttendeeService;
    this.agendaEventConferenceService = agendaEventConferenceService;
    this.agendaEventDatePollService = agendaEventDatePollService;
    this.agendaEventReminderService = agendaEventReminderService;
    this.agendaRemoteEventService = agendaRemoteEventService;
    this.agendaUserSettingsService = agendaUserSettingsService;
    this.agendaCalendarService = agendaCalendarService;
    this.profilePropertyService = profilePropertyService;
    this.portalConfigService = portalConfigService;
    this.permanentLinkService = permanentLinkService;
    this.translationService = translationService;
    this.identityManager = identityManager;
    this.spaceService = spaceService;
    this.userAcl = userAcl;
    this.meetingZone = meetingZone;
  }

  /**
   * Lists the current user's events from a start date, up to an end date or a
   * limit. With a {@code spaceId}, only the events of that space's calendar
   * are listed, and none when the space is missing or the user can't view it.
   *
   * @param start the window start, now when blank
   * @param end the window end, or blank to use the limit
   * @param spaceId the space to restrict to, or null or 0 for none
   * @param limit the maximum number of events
   * @return the events of the window
   * @throws IllegalAccessException when the user may not read the events
   */
  public AgendaEventCollectionModel getAgendaEvents(String start,
                                                    String end,
                                                    Long spaceId,
                                                    Integer limit) throws IllegalAccessException {
    if (limit == null) {
      limit = 0;
    }
    ZonedDateTime startDatetime = StringUtils.isBlank(start) ? ZonedDateTime.now(TIMEZONE) :
                                                             toZonedDateTime(start);
    ZonedDateTime endDatetime = null;
    if (StringUtils.isBlank(end)) {
      if (limit <= 0) {
        limit = 10;
      }
    } else {
      endDatetime = toZonedDateTime(end);
    }
    limit = Math.min(limit, MAX_LIMIT);
    long userIdentityId = getCurrentUserIdentityId();
    List<Long> ownerIds = spaceId == null || spaceId.longValue() == 0 ? null :
                                                                      getSpaceIdentityIds(Collections.singletonList(spaceId));
    if (ownerIds != null && ownerIds.isEmpty()) {
      // the scope's space is missing or not viewable: no owner filter would mean the whole agenda
      return new AgendaEventCollectionModel(Collections.emptyList(), start, end, limit);
    }
    // The answers the agenda page lists: a Yes given once every seat was
    // taken reads WAITING, and its event stays in the user's agenda
    EventFilter eventFilter = new EventFilter(userIdentityId,
                                              ownerIds,
                                              List.of(EventAttendeeResponse.ACCEPTED,
                                                      EventAttendeeResponse.TENTATIVE,
                                                      EventAttendeeResponse.NEEDS_ACTION,
                                                      EventAttendeeResponse.WAITING),
                                              startDatetime,
                                              endDatetime,
                                              limit);
    Map<Long, EventAttendeeList> readAttendees = new HashMap<>();
    List<Event> events = agendaEventService.getEvents(eventFilter, TIMEZONE, userIdentityId, readAttendees);
    return new AgendaEventCollectionModel(toAgendaEventModels(events, readAttendees), start, end, limit);
  }

  public AgendaEventModel getAgendaEventById(long eventId) throws ObjectNotFoundException, IllegalAccessException {
    Event event = agendaEventService.getEventById(eventId, TIMEZONE, getCurrentUserIdentityId());
    if (event == null) {
      throw new ObjectNotFoundException("Agenda Event with id %s not found".formatted(eventId));
    }
    AgendaEventModel model = toAgendaEventModel(event);
    fillSeats(model, event);
    return model;
  }

  /**
   * Creates an agenda event, optionally recurrent, with a server-side conflict
   * report over its attendees. When {@code failOnConflict} is true and at least
   * one attendee is busy or tentative in the window, creation is aborted.
   * <p>
   * The event goes to the space calendar that {@code spaceId} or {@code space}
   * names, which requires the right to write in that space; with neither, it goes
   * to the caller's own personal calendar.
   *
   * @param spaceId the space whose calendar receives the event, or null
   * @param summary the event's title
   * @param description the event's description
   * @param location the event's location
   * @param start the start date-time (ISO)
   * @param end the end date-time (ISO)
   * @param attendeeUsernames the attendees' usernames
   * @param recurrenceFrequency the recurrence frequency, or null for a single event
   * @param recurrenceInterval the recurrence interval
   * @param recurrenceUntil the recurrence end date
   * @param recurrenceCount the number of occurrences
   * @param failOnConflict whether an attendee's conflict aborts the creation
   * @param space the name of the space whose calendar receives the event, or null
   * @return the created event, with its conflict report unless the call is
   *         limited to a space
   * @throws IllegalAccessException when the caller may not write in the named space
   * @throws ObjectNotFoundException when the named space does not exist
   * @throws AgendaException when the event is invalid
   */
  public AgendaEventModel createAgendaEvent(Long spaceId,
                                            String summary,
                                            String description,
                                            String location,
                                            String start,
                                            String end,
                                            List<String> attendeeUsernames,
                                            String recurrenceFrequency,
                                            Integer recurrenceInterval,
                                            String recurrenceUntil,
                                            Integer recurrenceCount,
                                            Boolean failOnConflict,
                                            String space) throws IllegalAccessException,
                                                          ObjectNotFoundException,
                                                          AgendaException {
    long userIdentityId = getCurrentUserIdentityId();
    long calendarId;
    if (isSpaceGiven(spaceId, space)) {
      long resolvedSpaceId = resolveSpaceId(spaceId, space);
      checkSpaceCreatePermission(resolvedSpaceId);
      calendarId = getSpaceCalendarId(resolvedSpaceId);
    } else {
      calendarId = agendaCalendarService.getOrCreateCalendarByOwnerId(userIdentityId).getId();
    }
    EventRecurrence recurrence = buildRecurrence(recurrenceFrequency, recurrenceInterval, recurrenceUntil, recurrenceCount);
    if (recurrence != null) {
      meetingZone.checkZoneForSeries(getCurrentUserName());
    }
    ZonedDateTime startDate = toZonedDateTime(start);
    ZonedDateTime endDate = toZonedDateTime(end);
    List<EventAttendee> attendees = toEventAttendees(attendeeUsernames, true);

    // Compute the conflict report over the event window before writing anything
    ConflictsModel conflicts = computeConflicts(attendees, startDate, endDate);
    if (Boolean.TRUE.equals(failOnConflict) && !conflicts.isAllAvailable()) {
      throw new IllegalStateException("Event not created: %s attendee(s) have a conflict in the requested window"
          .formatted(conflicts.getConflicts().size()));
    }

    Event event = new Event(0l,
                            0l,
                            calendarId,
                            userIdentityId,
                            0l,
                            ZonedDateTime.now(),
                            ZonedDateTime.now(),
                            summary,
                            description,
                            location,
                            null,
                            meetingZone.getZoneToStore(getCurrentUserName()),
                            startDate,
                            endDate,
                            false,
                            EventAvailability.DEFAULT,
                            EventVisibility.DEFAULT,
                            EventStatus.CONFIRMED,
                            recurrence,
                            null,
                            new EventPermission(true, true, true),
                            true,
                            true);
    Event createdEvent = agendaEventService.createEvent(event,
                                                        attendees,
                                                        null,
                                                        getDefaultUserEventReminders(),
                                                        null,
                                                        null,
                                                        true,
                                                        userIdentityId);
    AgendaEventModel model = toAgendaEventModel(createdEvent);
    if (!isSpaceScoped()) {
      model.setConflicts(conflicts);
    }
    return model;
  }

  // Decline an event invitation for the current user. When occurrence_id is given this is a "this-and-following"
  // decline: it declines that occurrence AND every subsequent one of the series (it does not cancel a single date;
  // for cancelling only one date use cancel_agenda_event with occurrence_id).
  public void declineAgendaEventInvitation(Long eventId, String occurrenceId) throws IllegalAccessException,
                                                                              ObjectNotFoundException {
    if (eventId == null || eventId == 0) {
      throw new IllegalArgumentException(MSG_PARAMETER_EVENT_ID_MANDATORY);
    } else if (!userAcl.hasAccessPermission(AgendaEventAclPlugin.OBJECT_TYPE,
                                            String.valueOf(eventId),
                                            getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_ACCESS_EVENT.formatted(eventId));
    }
    if (StringUtils.isNotBlank(occurrenceId)) {
      agendaEventAttendeeService.sendUpcomingEventResponse(eventId,
                                                           toZonedDateTime(occurrenceId),
                                                           getCurrentUserIdentityId(),
                                                           EventAttendeeResponse.DECLINED);
    } else {
      agendaEventAttendeeService.sendEventResponse(eventId, getCurrentUserIdentityId(), EventAttendeeResponse.DECLINED);
    }
  }

  /**
   * Cancels one date of a series for everybody, and nothing else: the dates
   * before and after it are kept. Without a date it changes nothing. It once
   * declined the event for the user, and an approval given to it then, stored
   * by the tool's name alone, must never cancel the event for the others: that
   * is what {@link #deleteAgendaEvent(Long)} is approved for (EXO-98666).
   *
   * @param eventId the series
   * @param occurrenceId the date to cancel
   * @throws IllegalArgumentException when no date is given, or when the series
   *           has no such date
   * @throws IllegalAccessException when the user can't edit the event
   * @throws ObjectNotFoundException when the event doesn't exist
   * @throws AgendaException when the date can't be saved
   */
  public void cancelAgendaEvent(Long eventId, String occurrenceId) throws IllegalAccessException,
                                                                   ObjectNotFoundException,
                                                                   AgendaException {
    if (eventId == null || eventId == 0) {
      throw new IllegalArgumentException(MSG_PARAMETER_EVENT_ID_MANDATORY);
    }
    boolean canEdit = userAcl.hasEditPermission(AgendaEventAclPlugin.OBJECT_TYPE,
                                                String.valueOf(eventId),
                                                getCurrentUserAclIdentity());
    if (StringUtils.isBlank(occurrenceId)) {
      // An event the user can't read, or that is gone, says nothing of their
      // rights on it
      checkCancellation(canEdit
          || !userAcl.hasAccessPermission(AgendaEventAclPlugin.OBJECT_TYPE, String.valueOf(eventId), getCurrentUserAclIdentity()),
                        false);
    } else if (!canEdit) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_UPDATE.formatted(eventId));
    } else {
      cancelSingleOccurrence(eventId, toZonedDateTime(occurrenceId), getCurrentUserIdentityId());
    }
  }

  /**
   * Refuses what a user can't cancel, in words the user can read as they are.
   *
   * @param canEdit whether the user may edit the event
   * @param complete whether the call says what to cancel: a date, or a deletion
   * @throws IllegalArgumentException when they may not, or when no date is
   *           given
   */
  static void checkCancellation(boolean canEdit, boolean complete) {
    if (!canEdit) {
      throw new IllegalArgumentException(MSG_NOT_ALLOWED_TO_CANCEL);
    } else if (!complete) {
      throw new IllegalArgumentException(MSG_NO_DATE_TO_CANCEL);
    }
  }

  /**
   * Cancels one date of a series: the date gets a row of its own, whose status
   * is then cancelled, so that the series skips it and keeps every date before
   * and after it. The other people invited to that date are told it is
   * cancelled, once, unless it is already over.
   *
   * @param eventId the series
   * @param occurrenceId the date to cancel
   * @param userIdentityId identity of the user who cancels it
   * @throws IllegalArgumentException when the series has no such date
   * @throws AgendaException when the date can't be saved
   * @throws IllegalAccessException when the user can't change the event
   * @throws ObjectNotFoundException when the event doesn't exist
   */
  private void cancelSingleOccurrence(long eventId,
                                      ZonedDateTime occurrenceId,
                                      long userIdentityId) throws AgendaException,
                                                           IllegalAccessException,
                                                           ObjectNotFoundException {
    // The service creates a row for any day between the series' first and last
    // ones, and finds a date by its UTC day too: a day the series doesn't have
    // would be told as a cancelled date, or another date cancelled in its place
    Event series = agendaEventService.getEventById(eventId, TIMEZONE, userIdentityId);
    Event date = series == null ? null : agendaEventService.getEventOccurrence(eventId, occurrenceId, TIMEZONE, userIdentityId);
    if (date == null || !Utils.isSameSeriesDate(series, date.getOccurrence().getId(), occurrenceId)) {
      throw new IllegalArgumentException(MSG_NO_SUCH_DATE.formatted(eventId, occurrenceId));
    }
    cancelStoredDate(agendaEventService.saveEventExceptionalOccurrence(eventId, date.getOccurrence().getId()), userIdentityId);
  }

  /**
   * Cancels a date of a series that has a row of its own. The row stays, marked
   * as cancelled: without it the series would show its normal date again. The
   * other people invited to it are told, unless it is already cancelled or over.
   *
   * @param exceptionalOccurrence the date's row, its dates in UTC
   * @param userIdentityId identity of the user who cancels it
   * @throws IllegalAccessException when the user can't change the event
   * @throws ObjectNotFoundException when the event doesn't exist
   * @throws AgendaException when the date can't be saved
   */
  private void cancelStoredDate(Event exceptionalOccurrence, long userIdentityId) throws IllegalAccessException,
                                                                                  ObjectNotFoundException,
                                                                                  AgendaException {
    List<EventAttendee> attendees = getExistingEventAttendees(exceptionalOccurrence.getId());
    boolean tellInvited = ChangeNotice.isCancellationTold(exceptionalOccurrence, attendees, userIdentityId);
    agendaEventService.updateEventFields(exceptionalOccurrence.getId(),
                                         Collections.singletonMap("status",
                                                                  Collections.singletonList(EventStatus.CANCELLED.name())),
                                         false,
                                         false,
                                         userIdentityId);
    if (tellInvited) {
      // The messages name the person the event says changed it, and the ones on
      // the site and on mobile leave that person out
      exceptionalOccurrence.setModifierId(userIdentityId);
      // Told here: a change of fields would announce a modified date, not a
      // cancelled one
      AgendaEventModification cancellation = new AgendaEventModification(exceptionalOccurrence.getId(),
                                                                        exceptionalOccurrence.getCalendarId(),
                                                                        userIdentityId);
      cancellation.addModificationType(AgendaEventModificationType.DELETED);
      agendaEventAttendeeService.sendInvitations(exceptionalOccurrence, attendees, cancellation);
    }
  }

  /**
   * Refuses to move a date poll: its proposed dates would stay as they are,
   * while every vote would be erased.
   *
   * @param stored the event as stored
   * @param start new start, null when not given
   * @param end new end, null when not given
   * @throws IllegalArgumentException when the event is a date poll and its
   *           start or its end would change
   */
  static void checkDatePollNotMoved(Event stored, String start, String end) {
    if (stored.getStatus() == EventStatus.TENTATIVE
        && (ChangeNotice.isDateChanged(stored.getStart(), start, stored.isAllDay()) || ChangeNotice.isDateChanged(stored.getEnd(), end, stored.isAllDay()))) {
      throw new IllegalArgumentException(MSG_DATE_POLL_NOT_MOVED.formatted(stored.getId()));
    }
  }

  /**
   * Finds the dates of a series that were changed or answered on their own and
   * that a change would delete.
   *
   * @param agendaEventService reads the series' stored dates
   * @param stored the event as stored
   * @param start new start, null when not given
   * @param end new end, null when not given
   * @param recurrence new repetition, null when not given
   * @param userIdentityId the user the call runs as
   * @return those dates, in order, each the day it has in the series' own time
   *         zone, with its hour when the series has several dates a day; empty
   *         when the event isn't a series or when neither its dates nor its
   *         repetition are given
   * @throws IllegalAccessException when the user can't update the series
   * @throws ObjectNotFoundException when the series isn't found
   */
  static List<String> findLostDates(AgendaEventService agendaEventService,
                                    Event stored,
                                    String start,
                                    String end,
                                    EventRecurrence recurrence,
                                    long userIdentityId) throws IllegalAccessException, ObjectNotFoundException {
    if (stored.getRecurrence() == null || (StringUtils.isAllBlank(start, end) && recurrence == null)) {
      return Collections.emptyList();
    }
    return agendaEventService.getOccurrencesLostByChange(stored.getId(),
                                                         ChangeNotice.toEventDate(start, stored.isAllDay(), false),
                                                         ChangeNotice.toEventDate(end, stored.isAllDay(), true),
                                                         recurrence,
                                                         userIdentityId)
                             .stream()
                             .map(date -> date.getOccurrence().getId())
                             .sorted()
                             .map(date -> nameSeriesDate(stored, date))
                             .toList();
  }

  /**
   * @param series a series
   * @param occurrenceId one of its dates
   * @return its day in the series' own time zone, « 2027-03-01 », followed by
   *         its hour when several dates of the series share a day
   */
  private static String nameSeriesDate(Event series, ZonedDateTime occurrenceId) {
    String day = Utils.getSeriesDate(series, occurrenceId).toString();
    if (series.isAllDay() || !Utils.hasSeveralDatesADay(series.getRecurrence())) {
      return day;
    }
    ZoneId zone = series.getTimeZoneId() == null ? ZoneOffset.UTC : series.getTimeZoneId();
    return day + " " + occurrenceId.withZoneSameInstant(zone).toLocalTime().withNano(0);
  }

  /**
   * Refuses a change that would delete dates of a series changed or answered on
   * their own.
   *
   * @param eventId the series
   * @param lostDates the dates it would delete
   * @throws IllegalArgumentException when there is one
   */
  static void checkNoDateLost(long eventId, List<String> lostDates) {
    if (!lostDates.isEmpty()) {
      // every one of them: the user accepts to lose only dates they were told
      throw new IllegalArgumentException(MSG_DATES_LOST.formatted(eventId, lostDates.size(), String.join(", ", lostDates)));
    }
  }

  /**
   * Writes a start or an end for the update of fields, which keeps the first
   * ten characters of an all-day one.
   *
   * @param given the date given
   * @param date the same, as {@link ChangeNotice#toEventDate} reads it, null when blank
   * @param allDay whether the event lasts whole days
   * @return the value of the field
   */
  private static List<String> toDateField(String given, ZonedDateTime date, boolean allDay) {
    return Collections.singletonList(allDay && date != null ? AgendaDateUtils.toRFC3339Date(date) : AgendaDateUtils.withOffset(given));
  }

  /**
   * Answers Yes to an event as the current user, and reads the event back, as
   * {@link #respondToAgendaEvent(Long, String, String)} does: on a date whose
   * seats are all taken, the Yes joins the waiting list, which the answer read
   * back says.
   *
   * @param eventId the event's identifier
   * @return the event as the user now reads it
   * @throws IllegalAccessException when the user may not access the event, or
   *           may not answer it: not invited, and the event isn't open to them
   * @throws ObjectNotFoundException when the event does not exist
   */
  public AgendaEventModel acceptAgendaEventInvitation(Long eventId) throws IllegalAccessException, ObjectNotFoundException {
    if (eventId == null || eventId == 0) {
      throw new IllegalArgumentException(MSG_PARAMETER_EVENT_ID_MANDATORY);
    } else if (!userAcl.hasAccessPermission(AgendaEventAclPlugin.OBJECT_TYPE,
                                            String.valueOf(eventId),
                                            getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_ACCESS_EVENT.formatted(eventId));
    }
    agendaEventAttendeeService.sendEventResponse(eventId, getCurrentUserIdentityId(), EventAttendeeResponse.ACCEPTED);
    return getAgendaEventById(eventId);
  }

  /**
   * Invites users to an event the current user can edit, and sends the
   * invitation to the newly invited ones only; users already invited are
   * neither added again nor notified again. In a call limited to a space,
   * every invited user must be a member of that space.
   *
   * @param eventId the event
   * @param attendeeUsernames the logins to invite
   * @return the event
   * @throws IllegalAccessException when the current user can't edit the event,
   *           or, in a call limited to a space, a user isn't a member of it or
   *           the call's space can't be read
   * @throws ObjectNotFoundException when the event doesn't exist
   */
  public AgendaEventModel inviteUsersToAgendaEvent(Long eventId, List<String> attendeeUsernames) throws IllegalAccessException,
                                                                                                 ObjectNotFoundException {
    if (eventId == null || eventId == 0) {
      throw new IllegalArgumentException(MSG_PARAMETER_EVENT_ID_MANDATORY);
    } else if (CollectionUtils.isEmpty(attendeeUsernames)) {
      throw new IllegalArgumentException(MSG_PARAMETER_ATTENDEE_IS_MANDATORY);
    } else if (!userAcl.hasEditPermission(AgendaEventAclPlugin.OBJECT_TYPE,
                                          String.valueOf(eventId),
                                          getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_UPDATE.formatted(eventId));
    }
    checkScopeSpaceMembers(attendeeUsernames);
    EventAttendeeList attendeeList = agendaEventAttendeeService.getEventAttendees(eventId);
    List<EventAttendee> existingAttendees = attendeeList.getEventAttendees() == null ? Collections.emptyList() :
                                                                                     attendeeList.getEventAttendees();
    List<String> existingAttendeeUsernames = existingAttendees.stream()
                                                              .map(eat -> eat.getIdentityId())
                                                              .map(identityManager::getIdentity)
                                                              .filter(Identity::isUser)
                                                              .map(Identity::getRemoteId)
                                                              .toList();
    List<EventAttendee> invited = toEventAttendees(attendeeUsernames.stream()
                                                                    .filter(u -> !existingAttendeeUsernames.contains(u))
                                                                    .toList(),
                                                   false);
    List<EventAttendee> attendees = new ArrayList<>(invited);
    attendees.addAll(existingAttendees);
    Event event = agendaEventService.getEventById(eventId);
    agendaEventAttendeeService.saveEventAttendees(event,
                                                  attendees,
                                                  getCurrentUserIdentityId(),
                                                  false,
                                                  false,
                                                  null);
    sendInvitationsTo(event, invited, existingAttendees);
    return getAgendaEventById(eventId);
  }

  /**
   * Invites a space the current user can access to an event the current user
   * can edit, and sends the invitation to its members; a space already
   * invited is neither added again nor notified again. In a call limited to a
   * space, only that space can be invited.
   *
   * @param eventId the event
   * @param spaceId the space to invite
   * @return the event
   * @throws IllegalAccessException when the current user can't edit the event
   *           or access the space, or, in a call limited to a space, the space
   *           is another one or the call's space can't be read
   * @throws ObjectNotFoundException when the event doesn't exist
   */
  public AgendaEventModel inviteSpaceToAgendaEvent(Long eventId, Long spaceId) throws IllegalAccessException,
                                                                               ObjectNotFoundException {
    if (eventId == null || eventId == 0) {
      throw new IllegalArgumentException(MSG_PARAMETER_EVENT_ID_MANDATORY);
    } else if (spaceId == null || spaceId == 0) {
      throw new IllegalArgumentException("Parameter 'space_id' is mandatory");
    } else if (!userAcl.hasEditPermission(AgendaEventAclPlugin.OBJECT_TYPE,
                                          String.valueOf(eventId),
                                          getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_UPDATE.formatted(eventId));
    } else if (!userAcl.hasAccessPermission(SpaceAclPlugin.OBJECT_TYPE,
                                            String.valueOf(spaceId),
                                            getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_ACCESS_SPACE.formatted(spaceId));
    }
    checkScopeSpace(spaceId);
    EventAttendeeList attendeeList = agendaEventAttendeeService.getEventAttendees(eventId);
    List<EventAttendee> existingAttendees = attendeeList.getEventAttendees() == null ? Collections.emptyList() :
                                                                                     attendeeList.getEventAttendees();
    List<Long> existingAttendeeSpaces = existingAttendees.stream()
                                                         .map(eat -> eat.getIdentityId())
                                                         .map(identityManager::getIdentity)
                                                         .filter(Identity::isSpace)
                                                         .map(Identity::getRemoteId)
                                                         .map(spaceService::getSpaceByPrettyName)
                                                         .filter(Objects::nonNull)
                                                         .map(Space::getSpaceId)
                                                         .toList();
    if (!existingAttendeeSpaces.contains(spaceId)) {
      EventAttendee invited = new EventAttendee(0l, getSpaceIdentityId(spaceId), EventAttendeeResponse.NEEDS_ACTION);
      List<EventAttendee> attendees = new ArrayList<>(existingAttendees);
      attendees.add(invited);
      Event event = agendaEventService.getEventById(eventId);
      agendaEventAttendeeService.saveEventAttendees(event,
                                                    attendees,
                                                    getCurrentUserIdentityId(),
                                                    false,
                                                    false,
                                                    null);
      sendInvitationsTo(event, List.of(invited), existingAttendees);
    }
    return getAgendaEventById(eventId);
  }

  /**
   * Updates an agenda event: only the provided fields change, and its
   * recurrence may be set again. It reports the attendees' busy times in the
   * event's window, unless the call is limited to a space: the report reads
   * the attendees' own agendas, beyond the space. When fail_on_conflict is
   * true and an attendee is busy or tentative in the window, the update is
   * aborted; a call limited to a space can't ask for that.
   *
   * @param eventId the event
   * @param summary its new title, unchanged when blank
   * @param description its new description, unchanged when null
   * @param location its new location, unchanged when null
   * @param start its new start, unchanged when blank
   * @param end its new end, unchanged when blank
   * @param recurrenceFrequency its recurrence frequency, none to keep it; with
   *          the frequency it has already, what isn't given below is kept
   * @param recurrenceInterval its recurrence interval
   * @param recurrenceUntil the end of its recurrence
   * @param recurrenceCount its number of occurrences, -1 to remove its end
   *          when no other end is given
   * @param failOnConflict true to abort the update when an attendee is busy
   * @param acceptLostDates true when the user accepts to lose the dates of the
   *          series changed or answered on their own that it no longer has
   * @return the updated event, with its conflicts report unless the call is
   *         limited to a space
   * @throws IllegalArgumentException when the event is a date poll and its
   *           start or its end would change, or when such dates would be lost
   *           and the user hasn't accepted it
   * @throws IllegalAccessException when the current user can't edit the event
   * @throws ObjectNotFoundException when the event doesn't exist
   * @throws AgendaException when the event can't be saved
   */
  public AgendaEventModel updateAgendaEvent(Long eventId,
                                            String summary,
                                            String description,
                                            String location,
                                            String start,
                                            String end,
                                            String recurrenceFrequency,
                                            Integer recurrenceInterval,
                                            String recurrenceUntil,
                                            Integer recurrenceCount,
                                            Boolean failOnConflict,
                                            Boolean acceptLostDates) throws IllegalAccessException,
                                                                     ObjectNotFoundException,
                                                                     AgendaException {
    if (eventId == null || eventId == 0) {
      throw new IllegalArgumentException(MSG_PARAMETER_EVENT_ID_MANDATORY);
    } else if (!userAcl.hasEditPermission(AgendaEventAclPlugin.OBJECT_TYPE,
                                          String.valueOf(eventId),
                                          getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_UPDATE.formatted(eventId));
    }
    long userIdentityId = getCurrentUserIdentityId();
    Event existingEvent = agendaEventService.getEventById(eventId, TIMEZONE, userIdentityId);
    if (existingEvent == null) {
      throw new ObjectNotFoundException("Agenda Event with id %s not found".formatted(eventId));
    }
    checkDatePollNotMoved(existingEvent, start, end);
    EventRecurrence recurrence = buildRecurrence(existingEvent,
                                                 start,
                                                 recurrenceFrequency,
                                                 recurrenceInterval,
                                                 recurrenceUntil,
                                                 recurrenceCount);
    boolean madeRepeated = AgendaMeetingZone.isMadeRepeated(existingEvent, recurrence);
    if (madeRepeated) {
      meetingZone.checkZoneForSeries(getCurrentUserName());
    }
    if (!Boolean.TRUE.equals(acceptLostDates)) {
      checkNoDateLost(eventId, findLostDates(agendaEventService, existingEvent, start, end, recurrence, userIdentityId));
    }
    // Resolve the effective window (new values if provided, else the current event's) for the conflict report
    ZonedDateTime startDate = start != null ? ChangeNotice.toEventDate(start, existingEvent.isAllDay(), false) : existingEvent.getStart();
    ZonedDateTime endDate = end != null ? ChangeNotice.toEventDate(end, existingEvent.isAllDay(), true) : existingEvent.getEnd();
    List<EventAttendee> attendees = getExistingEventAttendees(eventId);
    ConflictsModel conflicts = computeConflicts(attendees, startDate, endDate);
    if (Boolean.TRUE.equals(failOnConflict) && !conflicts.isAllAvailable()) {
      throw new IllegalStateException("Event not updated: %s attendee(s) have a conflict in the requested window"
          .formatted(conflicts.getConflicts().size()));
    }

    // Read before the stored event is changed below
    boolean tellInvited = ChangeNotice.isChangeTold(existingEvent,
                                                    attendees,
                                                    userIdentityId,
                                                    location,
                                                    start,
                                                    end,
                                                    recurrence,
                                                    () -> agendaEventService.getExceptionalOccurrenceEvents(eventId,
                                                                                                            TIMEZONE,
                                                                                                            userIdentityId));
    // A start given alone moves the day the stored repetition names with it
    EventRecurrence newRecurrence = recurrence == null ? Utils.getRecurrenceMovedTo(existingEvent, startDate) : recurrence;
    if (newRecurrence != null) {
      // Recurrence changes require a full-event update (updateEventFields doesn't support recurrence)
      if (summary != null) {
        existingEvent.setSummary(summary);
      }
      if (description != null) {
        existingEvent.setDescription(description);
      }
      if (location != null) {
        existingEvent.setLocation(location);
      }
      existingEvent.setStart(startDate);
      existingEvent.setEnd(endDate);
      existingEvent.setRecurrence(newRecurrence);
      if (madeRepeated) {
        // As when the page makes it repeated: in UTC its hour would change with
        // the clocks of the person asking
        existingEvent.setTimeZoneId(meetingZone.getZoneToStore(getCurrentUserName()));
      }
      // A full update saves what it is given, and a null list, or a null
      // remote copy, means none: the stored participants, conferences, the
      // caller's reminders and the caller's link to the event's copy in a
      // remote calendar are handed back, so that the save keeps them and the
      // answers. Date options are kept when none are given
      agendaEventService.updateEvent(existingEvent,
                                     attendees,
                                     agendaEventConferenceService.getEventConferences(eventId),
                                     agendaEventReminderService.getEventReminders(eventId, userIdentityId),
                                     null,
                                     agendaRemoteEventService.findRemoteEvent(eventId, userIdentityId),
                                     tellInvited,
                                     userIdentityId);
    } else {
      Map<String, List<String>> fieldsToUpdate = new HashMap<>();
      if (summary != null) {
        fieldsToUpdate.put("summary", Collections.singletonList(summary));
      }
      if (description != null) {
        fieldsToUpdate.put("description", Collections.singletonList(description));
      }
      if (location != null) {
        fieldsToUpdate.put("location", Collections.singletonList(location));
      }
      if (start != null) {
        fieldsToUpdate.put("start", toDateField(start, startDate, existingEvent.isAllDay()));
      }
      if (end != null) {
        fieldsToUpdate.put("end", toDateField(end, endDate, existingEvent.isAllDay()));
      }
      if (!fieldsToUpdate.isEmpty()) {
        // A series' change reaches the dates it already stores, as in the page:
        // else the next days keep the former time people are told is changed
        boolean updateAllOccurrences = existingEvent.getRecurrence() != null;
        agendaEventService.updateEventFields(eventId, fieldsToUpdate, updateAllOccurrences, tellInvited, userIdentityId);
      }
    }
    AgendaEventModel model = getAgendaEventById(eventId);
    if (!isSpaceScoped()) {
      model.setConflicts(conflicts);
    }
    return model;
  }

  /**
   * Cancels an event for everybody, and tells the people invited: a meeting or
   * a whole series is deleted, as on the page. One date of a series that has a
   * row of its own is cancelled instead, so that it doesn't come back as the
   * series' normal date (EXO-98666).
   *
   * @param eventId the event
   * @throws IllegalAccessException when the user can't delete the event
   * @throws ObjectNotFoundException when the event doesn't exist
   * @throws AgendaException when the date can't be saved
   */
  public void deleteAgendaEvent(Long eventId) throws IllegalAccessException, ObjectNotFoundException, AgendaException {
    if (eventId == null || eventId == 0) {
      throw new IllegalArgumentException(MSG_PARAMETER_EVENT_ID_MANDATORY);
    } else if (!userAcl.hasDeletePermission(AgendaEventAclPlugin.OBJECT_TYPE,
                                            String.valueOf(eventId),
                                            getCurrentUserAclIdentity())) {
      throw new IllegalAccessException("User isn't allowed to delete the event with id %s".formatted(eventId));
    }
    long userIdentityId = getCurrentUserIdentityId();
    Event event = agendaEventService.getEventById(eventId, TIMEZONE, userIdentityId);
    if (event != null && event.getParentId() > 0 && event.getOccurrence() != null) {
      cancelStoredDate(event, userIdentityId);
    } else {
      agendaEventService.deleteEventById(eventId, userIdentityId);
    }
  }

  // ==========================================================================
  // Date polls (expose AgendaEventDatePollService)
  // ==========================================================================

  /**
   * Create a date poll: a TENTATIVE event carrying several proposed slots that attendees can vote on.
   * Each proposed slot is a "&lt;startRFC3339&gt;|&lt;endRFC3339&gt;" string. When rank_slots_by_availability is
   * true, slots are ordered so the ones with the most available internal attendees come first. Every poll must
   * belong to a space: pass either space_id or a space name via the 'space' parameter (resolved to resolvedSpaceId).
   */
  public DatePollModel createDatePoll(Long spaceId,
                                      String title,
                                      List<String> proposedSlots,
                                      List<String> attendeeUsernames,
                                      String description,
                                      Boolean rankSlotsByAvailability,
                                      String space) throws IllegalAccessException,
                                                    ObjectNotFoundException,
                                                    AgendaException {
    if (CollectionUtils.isEmpty(proposedSlots)) {
      throw new IllegalArgumentException("Parameter 'proposed_slots' is mandatory (at least one '<start>|<end>' slot)");
    }
    long resolvedSpaceId = resolveSpaceId(spaceId, space);
    checkSpaceCreatePermission(resolvedSpaceId);
    long userIdentityId = getCurrentUserIdentityId();
    List<EventAttendee> attendees = toEventAttendees(attendeeUsernames, true);
    List<EventDateOption> dateOptions = new ArrayList<>();
    for (String slot : proposedSlots) {
      String[] parts = slot.split("\\|");
      if (parts.length != 2) {
        throw new IllegalArgumentException("Invalid slot '%s', expected '<startRFC3339>|<endRFC3339>'".formatted(slot));
      }
      dateOptions.add(new EventDateOption(0l, 0l, toZonedDateTime(parts[0].trim()), toZonedDateTime(parts[1].trim()), false, false, null));
    }
    if (Boolean.TRUE.equals(rankSlotsByAvailability)) {
      dateOptions = rankDateOptionsByAvailability(dateOptions, attendees);
    }
    ZonedDateTime overallStart = dateOptions.stream().map(EventDateOption::getStart).min(Comparator.naturalOrder()).orElseThrow();
    ZonedDateTime overallEnd = dateOptions.stream().map(EventDateOption::getEnd).max(Comparator.naturalOrder()).orElseThrow();
    Event event = new Event(0l,
                            0l,
                            getSpaceCalendarId(resolvedSpaceId),
                            userIdentityId,
                            0l,
                            ZonedDateTime.now(),
                            ZonedDateTime.now(),
                            title,
                            description,
                            null,
                            null,
                            meetingZone.getZoneToStore(getCurrentUserName()),
                            overallStart,
                            overallEnd,
                            false,
                            EventAvailability.DEFAULT,
                            EventVisibility.DEFAULT,
                            EventStatus.TENTATIVE,
                            null,
                            null,
                            new EventPermission(true, true, true),
                            true,
                            true);
    Event createdEvent = agendaEventService.createEvent(event,
                                                        attendees,
                                                        null,
                                                        getDefaultUserEventReminders(),
                                                        dateOptions,
                                                        null,
                                                        true,
                                                        userIdentityId);
    return getDatePollResults(createdEvent.getId());
  }

  // Cast the current user's votes on a date poll: accepted_slot_ids are the date-option ids the user accepts.
  public DatePollModel voteDatePoll(Long eventId, List<Long> acceptedSlotIds) throws ObjectNotFoundException,
                                                                              IllegalAccessException {
    if (eventId == null || eventId == 0) {
      throw new IllegalArgumentException(MSG_PARAMETER_EVENT_ID_MANDATORY);
    }
    if (!userAcl.hasAccessPermission(AgendaEventAclPlugin.OBJECT_TYPE, String.valueOf(eventId), getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_ACCESS_EVENT.formatted(eventId));
    }
    agendaEventDatePollService.saveEventVotes(eventId,
                                              acceptedSlotIds == null ? Collections.emptyList() : acceptedSlotIds,
                                              getCurrentUserIdentityId());
    return getDatePollResults(eventId);
  }

  // Return the current tally of a date poll: each proposed slot with its vote count and the usernames who voted.
  public DatePollModel getDatePollResults(long eventId) throws ObjectNotFoundException, IllegalAccessException {
    if (eventId == 0) {
      throw new IllegalArgumentException(MSG_PARAMETER_EVENT_ID_MANDATORY);
    }
    if (!userAcl.hasAccessPermission(AgendaEventAclPlugin.OBJECT_TYPE, String.valueOf(eventId), getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_ACCESS_EVENT.formatted(eventId));
    }
    Event event = agendaEventService.getEventById(eventId, TIMEZONE, getCurrentUserIdentityId());
    if (event == null) {
      throw new ObjectNotFoundException("Agenda Event with id %s not found".formatted(eventId));
    }
    List<EventDateOption> options = agendaEventDatePollService.getEventDateOptions(eventId, TIMEZONE);
    List<DatePollOptionModel> optionModels = options.stream().map(this::toDatePollOptionModel).toList();
    return new DatePollModel(eventId, event.getSummary(), optionModels);
  }

  /**
   * Confirms a date poll on one of its proposed dates, which turns it into a
   * confirmed event on that date, and reports the attendees' busy times in
   * that window. In a call limited to a space, the report is left out: it
   * reads the attendees' own agendas, beyond the space.
   *
   * @param dateOptionId the chosen date option
   * @return the confirmed event, with its conflicts report unless the call is
   *         limited to a space
   * @throws ObjectNotFoundException when the date option doesn't exist
   * @throws IllegalAccessException when the current user can't edit the event
   */
  public AgendaEventModel confirmDatePoll(Long dateOptionId) throws ObjectNotFoundException, IllegalAccessException {
    if (dateOptionId == null || dateOptionId == 0) {
      throw new IllegalArgumentException("Parameter 'date_option_id' is mandatory");
    }
    EventDateOption dateOption = agendaEventDatePollService.getEventDateOption(dateOptionId, TIMEZONE);
    if (dateOption == null) {
      throw new ObjectNotFoundException("Event Date Option with id %s not found".formatted(dateOptionId));
    }
    long eventId = dateOption.getEventId();
    if (!userAcl.hasEditPermission(AgendaEventAclPlugin.OBJECT_TYPE, String.valueOf(eventId), getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_UPDATE.formatted(eventId));
    }
    long userIdentityId = getCurrentUserIdentityId();
    agendaEventService.selectEventDateOption(eventId, dateOptionId, userIdentityId);
    AgendaEventModel model = getAgendaEventById(eventId);
    if (isSpaceScoped()) {
      return model;
    }
    List<EventAttendee> attendees = getExistingEventAttendees(eventId);
    ConflictsModel conflicts = computeConflicts(attendees,
                                                dateOption.getStart(),
                                                dateOption.getEnd());
    model.setConflicts(conflicts);
    return model;
  }

  /**
   * @return the space the current call is limited to, null when it isn't
   * @throws IllegalStateException when the call's identity can't be read
   */
  protected Long getScopeSpaceId() {
    ActingIdentity identity = McpToolUtils.getCurrentActingIdentity();
    return identity == null ? null : identity.spaceScope();
  }

  /**
   * @return true when the current call is limited to a space; also true when
   *         its identity can't be read, which a limited call must never be
   *         taken for the opposite of
   */
  protected boolean isSpaceScoped() {
    try {
      return getScopeSpaceId() != null;
    } catch (IllegalStateException e) {
      return true;
    }
  }

  /**
   * Checks the users a call limited to a space invites are members of that
   * space. The space scope reads the space of the event only, so the people
   * the call names are checked here. A call that isn't limited is not
   * checked; one whose identity can't be read is refused.
   *
   * @param usernames the logins the call invites
   * @throws IllegalAccessException when the call is limited to a space one of
   *           them isn't a member of, or its identity can't be read
   */
  private void checkScopeSpaceMembers(List<String> usernames) throws IllegalAccessException {
    Long scopeSpaceId;
    try {
      scopeSpaceId = getScopeSpaceId();
    } catch (IllegalStateException e) {
      throw new IllegalAccessException(MSG_SCOPE_UNREADABLE);
    }
    if (scopeSpaceId == null) {
      return;
    }
    Space space = spaceService.getSpaceById(scopeSpaceId);
    for (String username : usernames) {
      if (space == null || !spaceService.isMember(space, username)) {
        throw new IllegalAccessException(MSG_NOT_SCOPE_SPACE_MEMBER.formatted(username));
      }
    }
  }

  /**
   * Checks the users an availability read asks about are members of the space
   * it names, which the caller must be able to reach: the read answers about
   * the people of that space only. A call limited to a space reads that space
   * (the space scope fills it in, and refuses another), so a digital worker
   * reads the availability of its space's members only; it is checked again
   * here, and a limited call with no space, another space, or an identity
   * that can't be read is refused. A call that isn't limited and names no
   * space is not checked. The whole call is refused on the first user who
   * isn't a member, never answered for the others.
   *
   * @param spaceId the space the call names, null for none
   * @param usernames the users it asks about
   * @throws IllegalAccessException when one of them isn't a member of the
   *           space, the caller can't reach it, or the call is limited to
   *           another space or its identity can't be read
   */
  private void checkSpaceMembers(Long spaceId, List<String> usernames) throws IllegalAccessException {
    Long scopeSpaceId;
    try {
      scopeSpaceId = getScopeSpaceId();
    } catch (IllegalStateException e) {
      throw new IllegalAccessException(MSG_SCOPE_UNREADABLE);
    }
    if (scopeSpaceId != null && !scopeSpaceId.equals(spaceId)) {
      throw new IllegalAccessException(MSG_NOT_SCOPE_SPACE.formatted(spaceId));
    }
    if (spaceId == null) {
      return;
    }
    Space space = spaceService.getSpaceById(spaceId);
    if (space == null) {
      throw new IllegalArgumentException(MSG_AVAILABILITY_SPACE_NOT_FOUND.formatted(spaceId));
    } else if (!userAcl.hasAccessPermission(SpaceAclPlugin.OBJECT_TYPE, String.valueOf(spaceId), getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_ACCESS_SPACE.formatted(spaceId));
    }
    for (String username : usernames) {
      if (!spaceService.isMember(space, username)) {
        throw new IllegalAccessException(MSG_NOT_SPACE_MEMBER.formatted(username, spaceId));
      }
    }
  }

  /**
   * Checks the space a call limited to a space invites is that space itself.
   * A call that isn't limited is not checked; one whose identity can't be
   * read is refused.
   *
   * @param spaceId the space the call invites
   * @throws IllegalAccessException when the call is limited to another space,
   *           or its identity can't be read
   */
  private void checkScopeSpace(Long spaceId) throws IllegalAccessException {
    Long scopeSpaceId;
    try {
      scopeSpaceId = getScopeSpaceId();
    } catch (IllegalStateException e) {
      throw new IllegalAccessException(MSG_SCOPE_UNREADABLE);
    }
    if (scopeSpaceId != null && !scopeSpaceId.equals(spaceId)) {
      throw new IllegalAccessException(MSG_NOT_SCOPE_SPACE.formatted(spaceId));
    }
  }

  /**
   * Sends the invitation of an event to the attendees just added, and to them
   * only. The notification is given every attendee, so that it names them
   * all, and leaves out of its recipients every user who already attends, by
   * name, as a guest or through an invited space, whom a newly invited space,
   * or a name, would otherwise invite again.
   *
   * @param event the event
   * @param invited the attendees just added, none to send nothing
   * @param existing the attendees the event had before
   */
  private void sendInvitationsTo(Event event, List<EventAttendee> invited, List<EventAttendee> existing) {
    if (event == null || invited.isEmpty()) {
      return;
    }
    AgendaEventModification modification = new AgendaEventModification(event.getId(),
                                                                        event.getCalendarId(),
                                                                        getCurrentUserIdentityId());
    modification.addModificationType(AgendaEventModificationType.ADDED);
    List<EventAttendee> attendees = new ArrayList<>(invited);
    attendees.addAll(existing);
    agendaEventAttendeeService.sendInvitations(event, attendees, getAttendingUsernames(existing), modification);
  }

  /**
   * @param attendees attendees of an event
   * @return the usernames of the users who attend through them: each user
   *         or guest attendee, and each member of a space attendee
   */
  private Set<String> getAttendingUsernames(List<EventAttendee> attendees) {
    Set<String> usernames = new HashSet<>();
    for (EventAttendee attendee : attendees) {
      Identity identity = identityManager.getIdentity(attendee.getIdentityId());
      if (identity == null) {
        continue;
      }
      if (identity.isUser() || AgendaGuestUserIdentityProvider.NAME.equals(identity.getProviderId())) {
        usernames.add(identity.getRemoteId());
      } else if (identity.isSpace()) {
        Space space = spaceService.getSpaceByPrettyName(identity.getRemoteId());
        if (space != null && space.getMembers() != null) {
          usernames.addAll(Arrays.asList(space.getMembers()));
        }
      }
    }
    return usernames;
  }

  // ==========================================================================
  // Free / busy + suggestions
  // ==========================================================================

  /**
   * Returns each named user's busy and free time blocks over a window.
   * <p>
   * Glue only: usernames and RFC3339 bounds are resolved here, the ACL, the
   * sharing setting and the free/busy algebra all belong to
   * {@link AgendaAvailabilityService}. Asking about a user who does not
   * disclose their busy time to the caller is refused, not silently omitted:
   * an omitted user would read as one with nothing in their calendar.
   *
   * With a space, every user must be one of its members ({@link #checkSpaceMembers}).
   *
   * @param usernames the users to report on
   * @param start window start, RFC3339
   * @param end window end, RFC3339
   * @param spaceId the space whose members the users must all be, null for
   *          none; a call limited to a space always has that space
   * @return one entry per username that resolved to an identity
   * @throws IllegalAccessException when the caller may not read one of them,
   *           one of them isn't a member of the space, the caller can't reach
   *           the space, or the call is limited to another space or its
   *           identity can't be read
   * @throws IllegalArgumentException when a mandatory argument is missing or
   *           invalid, or the space doesn't exist
   */
  public List<AvailabilityModel> getAvailability(List<String> usernames,
                                                 String start,
                                                 String end,
                                                 Long spaceId) throws IllegalAccessException {
    if (CollectionUtils.isEmpty(usernames)) {
      throw new IllegalArgumentException("Parameter 'usernames' is mandatory");
    }
    checkSpaceMembers(spaceId, usernames);
    Map<Long, String> usernamesByIdentityId = resolveUsers(usernames);
    if (usernamesByIdentityId.isEmpty()) {
      return List.of();
    }
    List<UserAvailability> availabilities = agendaAvailabilityService.getAvailability(List.copyOf(usernamesByIdentityId.keySet()),
                                                                                      toZonedDateTime(start),
                                                                                      toZonedDateTime(end),
                                                                                      getCurrentUserIdentityId());
    return availabilities.stream()
                         .map(availability -> new AvailabilityModel(usernamesByIdentityId.get(availability.getIdentityId()),
                                                                    toTimeBlocks(availability.getBusy()),
                                                                    toTimeBlocks(availability.getFree())))
                         .toList();
  }

  /**
   * Suggests candidate slots of at least {@code duration_minutes} over which
   * every attendee is free.
   * <p>
   * Glue only. Note that this refuses outright when one attendee's
   * availability is not disclosed to the caller — whether because the calendar
   * ACL says so or because that attendee shares their busy time more narrowly:
   * a suggestion computed from a subset of the attendees would read as a whole
   * answer.
   *
   * @param attendees the users who must all be free
   * @param durationMinutes the wanted slot length, in minutes
   * @param windowStart earliest acceptable start, RFC3339
   * @param windowEnd latest acceptable end, RFC3339
   * @param constraints optional free text; "mornings" and "afternoons" are
   *          honoured
   * @param spaceId the space whose members the attendees must all be, null
   *          for none; a call limited to a space always has that space
   * @return the candidate slots, earliest first
   * @throws IllegalAccessException when the caller may not read one of them,
   *           one of them isn't a member of the space, the caller can't reach
   *           the space, or the call is limited to another space or its
   *           identity can't be read
   * @throws IllegalArgumentException when a mandatory argument is missing or
   *           invalid, or the space doesn't exist
   */
  public List<TimeBlockModel> suggestMeetingTime(List<String> attendees,
                                                 Integer durationMinutes,
                                                 String windowStart,
                                                 String windowEnd,
                                                 String constraints,
                                                 Long spaceId) throws IllegalAccessException {
    if (CollectionUtils.isEmpty(attendees)) {
      throw new IllegalArgumentException(MSG_PARAMETER_ATTENDEE_IS_MANDATORY);
    }
    checkSpaceMembers(spaceId, attendees);
    if (durationMinutes == null || durationMinutes <= 0) {
      throw new IllegalArgumentException("Parameter 'duration_minutes' must be a positive number of minutes");
    }
    Map<Long, String> usernamesByIdentityId = resolveUsers(attendees);
    if (usernamesByIdentityId.isEmpty()) {
      return List.of();
    }
    String constraint = constraints == null ? "" : constraints.toLowerCase();
    return toTimeBlocks(agendaAvailabilityService.suggestMeetingTime(List.copyOf(usernamesByIdentityId.keySet()),
                                                                     Duration.ofMinutes(durationMinutes),
                                                                     toZonedDateTime(windowStart),
                                                                     toZonedDateTime(windowEnd),
                                                                     constraint.contains("morning"),
                                                                     constraint.contains("afternoon"),
                                                                     MAX_LIMIT,
                                                                     getCurrentUserIdentityId()));
  }

  // ==========================================================================
  // Parity tools (attendees, responses, reminders, conference, search)
  // ==========================================================================

  // List the attendees of an event together with their response (ACCEPTED/DECLINED/TENTATIVE/NEEDS_ACTION).
  public List<AgendaEventAttendeeModel> getEventAttendees(long eventId) throws IllegalAccessException {
    if (eventId == 0) {
      throw new IllegalArgumentException(MSG_PARAMETER_EVENT_ID_MANDATORY);
    }
    if (!userAcl.hasAccessPermission(AgendaEventAclPlugin.OBJECT_TYPE, String.valueOf(eventId), getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_ACCESS_EVENT.formatted(eventId));
    }
    // Read as the user, so a private event of a calendar shared with them
    // (EXO-90357) comes back masked and names nobody
    return getEventAttendees(agendaEventService.getEventById(eventId, TIMEZONE, getCurrentUserIdentityId()));
  }

  // Respond to an event as the current user with ACCEPTED, DECLINED or TENTATIVE (comment is not persisted): as an
  // invited attendee, or as any viewer of an open event (the Service applies the rule, this tool adds no check).
  public AgendaEventModel respondToAgendaEvent(Long eventId,
                                               String response,
                                               String comment) throws ObjectNotFoundException, IllegalAccessException {
    if (eventId == null || eventId == 0) {
      throw new IllegalArgumentException(MSG_PARAMETER_EVENT_ID_MANDATORY);
    }
    if (StringUtils.isBlank(response)) {
      throw new IllegalArgumentException("Parameter 'response' is mandatory (ACCEPTED, DECLINED or TENTATIVE)");
    }
    EventAttendeeResponse attendeeResponse = EventAttendeeResponse.valueOf(response.trim().toUpperCase());
    // WAITING is what a Yes becomes on a full date, never an answer to give
    if (attendeeResponse == EventAttendeeResponse.NEEDS_ACTION || attendeeResponse == EventAttendeeResponse.WAITING) {
      throw new IllegalArgumentException("Response " + attendeeResponse.name()
          + " isn't allowed, use ACCEPTED, DECLINED or TENTATIVE");
    }
    if (!userAcl.hasAccessPermission(AgendaEventAclPlugin.OBJECT_TYPE, String.valueOf(eventId), getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_ACCESS_EVENT.formatted(eventId));
    }
    agendaEventAttendeeService.sendEventResponse(eventId, getCurrentUserIdentityId(), attendeeResponse);
    return getAgendaEventById(eventId);
  }

  // Set the current user's reminders on an event; each reminder is a "<number> <MINUTE|HOUR|DAY|WEEK>" string.
  public List<String> setEventReminders(Long eventId, List<String> reminders) throws IllegalAccessException, AgendaException {
    if (eventId == null || eventId == 0) {
      throw new IllegalArgumentException(MSG_PARAMETER_EVENT_ID_MANDATORY);
    }
    if (!userAcl.hasAccessPermission(AgendaEventAclPlugin.OBJECT_TYPE, String.valueOf(eventId), getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_ACCESS_EVENT.formatted(eventId));
    }
    long userIdentityId = getCurrentUserIdentityId();
    List<EventReminder> eventReminders = new ArrayList<>();
    if (reminders != null) {
      for (String reminder : reminders) {
        eventReminders.add(parseReminder(reminder, userIdentityId));
      }
    }
    Event event = agendaEventService.getEventById(eventId);
    agendaEventReminderService.saveEventReminders(event, eventReminders, userIdentityId);
    return agendaEventReminderService.getEventReminders(eventId, userIdentityId)
                                     .stream()
                                     .map(r -> "%s %s".formatted(r.getBefore(), r.getBeforePeriodType()))
                                     .toList();
  }

  // Return the web-conference (e.g. Jitsi) link attached to an event, if any.
  public ConferenceModel getEventConference(long eventId) throws IllegalAccessException {
    if (eventId == 0) {
      throw new IllegalArgumentException(MSG_PARAMETER_EVENT_ID_MANDATORY);
    }
    if (!userAcl.hasAccessPermission(AgendaEventAclPlugin.OBJECT_TYPE, String.valueOf(eventId), getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_ACCESS_EVENT.formatted(eventId));
    }
    Event event = agendaEventService.getEventById(eventId, TIMEZONE, getCurrentUserIdentityId());
    // A masked event (EXO-90357) has no conference to give: the link is part
    // of the content withheld from a reader admitted by a share alone
    List<EventConference> conferences = event == null || event.isMasked() ? Collections.emptyList()
                                                                         : agendaEventConferenceService.getEventConferences(eventId);
    if (CollectionUtils.isEmpty(conferences)) {
      return new ConferenceModel(null, null);
    }
    EventConference conference = conferences.get(0);
    return new ConferenceModel(conference.getType(), conference.getUrl());
  }

  // Attach (or, when url is blank, remove) a web-conference link on an event. Defaults the type to "web".
  public ConferenceModel setEventConference(Long eventId, String url, String type) throws IllegalAccessException {
    if (eventId == null || eventId == 0) {
      throw new IllegalArgumentException(MSG_PARAMETER_EVENT_ID_MANDATORY);
    }
    if (!userAcl.hasEditPermission(AgendaEventAclPlugin.OBJECT_TYPE, String.valueOf(eventId), getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_UPDATE.formatted(eventId));
    }
    if (StringUtils.isBlank(url)) {
      agendaEventConferenceService.saveEventConferences(eventId, Collections.emptyList());
      return new ConferenceModel(null, null);
    }
    EventConference conference = new EventConference();
    conference.setEventId(eventId);
    conference.setType(StringUtils.isBlank(type) ? "web" : type);
    conference.setUrl(url);
    agendaEventConferenceService.saveEventConferences(eventId, Collections.singletonList(conference));
    return new ConferenceModel(conference.getType(), conference.getUrl());
  }

  /**
   * Keyword search over the agenda events the current user can access,
   * optionally restricted to a space. The search index has no date-range
   * filter, so start and end are applied as a post-filter here. With a
   * {@code spaceId}, only the events of that space's own calendar are kept:
   * the index matches an event that merely invites the space too, and that one
   * belongs to the owner of its calendar. None when the space is missing or
   * the user can't view it.
   *
   * @param query the keywords, mandatory
   * @param start the window start, or blank for none
   * @param end the window end, or blank for none
   * @param spaceId the space to restrict to, or null or 0 for none
   * @return the matching events
   */
  public List<AgendaEventModel> searchAgendaEvents(String query,
                                                   String start,
                                                   String end,
                                                   Long spaceId) {
    if (StringUtils.isBlank(query)) {
      throw new IllegalArgumentException("Parameter 'query' is mandatory");
    }
    long userIdentityId = getCurrentUserIdentityId();
    List<Long> spaceIdentityIds = spaceId == null || spaceId == 0 ? null
                                                                   : getSpaceIdentityIds(Collections.singletonList(spaceId));
    if (spaceIdentityIds != null && spaceIdentityIds.isEmpty()) {
      // the scope's space is missing or not viewable: no owner filter would mean the whole agenda
      return Collections.emptyList();
    }
    AgendaEventSearchFilter filter = new AgendaEventSearchFilter(userIdentityId,
                                                                 TIMEZONE,
                                                                 query,
                                                                 spaceIdentityIds,
                                                                 null,
                                                                 null,
                                                                 0,
                                                                 MAX_LIMIT);
    List<EventSearchResult> results = agendaEventService.search(filter);
    ZonedDateTime startFilter = StringUtils.isBlank(start) ? null : toZonedDateTime(start);
    ZonedDateTime endFilter = StringUtils.isBlank(end) ? null : toZonedDateTime(end);
    List<EventSearchResult> shownResults =
        results.stream()
               .filter(event -> startFilter == null || event.getEnd() == null || !event.getEnd().isBefore(startFilter))
               .filter(event -> endFilter == null || event.getStart() == null || !event.getStart().isAfter(endFilter))
               .filter(event -> isOwnedByOneOf(event.getCalendarId(), spaceIdentityIds))
               .toList();
    Map<Long, EventAttendeeList> readAttendees =
        agendaEventAttendeeService.getEventAttendeesByEventIds(getShownContentEventIds(shownResults));
    return toAgendaEventModels(shownResults, readAttendees);
  }

  // Report the clashes already on the current user's own calendar over a window, computed server-side: the
  // overlapping events are found, grouped and ordered here, so nothing about this result needs sorting, grouping,
  // deduplicating or renumbering. Two events that merely touch - one ending exactly when the next begins - are NOT a
  // clash and never appear together. Grouping is transitive, so a group of three may hold two events that do not
  // themselves overlap, and a group's start/end is the stretch it covers, not a window in which all of its events
  // are present. Declined, cancelled and free-time events are already excluded. Only the caller's own calendar is
  // ever read; for someone else's schedule use get_availability, which discloses times and never titles.
  public ScheduleConflictsModel getScheduleConflicts(String start, String end) throws IllegalAccessException {
    if (StringUtils.isBlank(start) || StringUtils.isBlank(end)) {
      throw new IllegalArgumentException(MSG_PARAMETER_WINDOW_MANDATORY);
    }
    ScheduleConflicts conflicts = agendaScheduleConflictService.getScheduleConflicts(toZonedDateTime(start),
                                                                                     toZonedDateTime(end),
                                                                                     getCurrentUserIdentityId());
    return new ScheduleConflictsModel(conflicts.getConflicts()
                                               .stream()
                                               .map(this::toScheduleConflictGroupModel)
                                               .toList(),
                                      start,
                                      end,
                                      conflicts.isTruncated());
  }

  // ==========================================================================
  // Scheduling helpers
  // ==========================================================================

  /**
   * Resolves usernames to identity ids, keeping the order they were asked in
   * and dropping the ones that resolve to nothing.
   *
   * @param usernames the usernames to resolve
   * @return the usernames that resolved, keyed by their identity id
   */
  private Map<Long, String> resolveUsers(List<String> usernames) {
    Map<Long, String> usernamesByIdentityId = new LinkedHashMap<>();
    for (String username : usernames) {
      Identity identity = identityManager.getOrCreateUserIdentity(username);
      if (identity != null) {
        usernamesByIdentityId.put(identity.getIdentityId(), username);
      }
    }
    return usernamesByIdentityId;
  }

  /**
   * Reads back the username behind an identity id.
   *
   * @param identityId the identity to name
   * @return the username, or {@code null} when the identity is unknown
   */
  private String usernameOf(long identityId) {
    Identity identity = identityManager.getIdentity(String.valueOf(identityId));
    return identity == null ? null : identity.getRemoteId();
  }

  /**
   * Collects the identity ids of an event's attendees.
   *
   * @param attendees the attendees, possibly {@code null}
   * @return their identity ids, never {@code null}
   */
  private List<Long> toIdentityIds(List<EventAttendee> attendees) {
    return attendees == null ? List.of() : attendees.stream().map(EventAttendee::getIdentityId).toList();
  }

  /**
   * Maps the service's time blocks to their RFC3339 tool representation.
   *
   * @param blocks the blocks to map
   * @return the mapped blocks, in the same order
   */
  private List<TimeBlockModel> toTimeBlocks(List<TimeBlock> blocks) {
    return blocks.stream().map(block -> toTimeBlock(block.getStart(), block.getEnd())).toList();
  }

  /**
   * Builds the attendee clash report decorating a create, update or date-poll
   * confirmation.
   * <p>
   * Glue only. The report covers the attendees the acting user is allowed to
   * read and names the ones it could not check, so a caller must read
   * {@code all_available} as "no clash was found", never as "everyone is
   * free" — see {@link AvailabilityConflicts}.
   *
   * @param attendees the event's attendees
   * @param start proposed window start
   * @param end proposed window end
   * @return the clash report
   */
  private ConflictsModel computeConflicts(List<EventAttendee> attendees, ZonedDateTime start, ZonedDateTime end) {
    AvailabilityConflicts availabilityConflicts = agendaAvailabilityService.getConflicts(toIdentityIds(attendees),
                                                                                        start,
                                                                                        end,
                                                                                        getCurrentUserIdentityId());
    List<AttendeeConflictModel> conflicts = availabilityConflicts.getConflicts()
                                                                 .stream()
                                                                 .map(conflict -> new AttendeeConflictModel(usernameOf(conflict.getIdentityId()),
                                                                                                            CONFLICT_STATUS_BUSY,
                                                                                                            toTimeBlock(conflict.getOverlap()
                                                                                                                                .getStart(),
                                                                                                                        conflict.getOverlap()
                                                                                                                                .getEnd())))
                                                                 .toList();
    List<String> notDisclosed = availabilityConflicts.getNotDisclosedIdentityIds()
                                                     .stream()
                                                     .map(this::usernameOf)
                                                     .filter(Objects::nonNull)
                                                     .toList();
    return new ConflictsModel(availabilityConflicts.isAllAvailable(), conflicts, notDisclosed);
  }

  /**
   * Orders date-poll slots so the ones suiting the most attendees come first.
   * <p>
   * Glue only; the ordering, and the ACL that decides which attendees can be
   * counted, belong to {@link AgendaAvailabilityService}.
   *
   * @param dateOptions the options to order
   * @param attendees the event's attendees
   * @return the options, most-available first
   */
  private List<EventDateOption> rankDateOptionsByAvailability(List<EventDateOption> dateOptions,
                                                              List<EventAttendee> attendees) {
    return agendaAvailabilityService.rankDateOptionsByAvailability(dateOptions,
                                                                   toIdentityIds(attendees),
                                                                   getCurrentUserIdentityId());
  }

  /**
   * Builds the repetition a change of an event saves: the stored one completed
   * with what is given when its frequency is given again, a new one otherwise.
   *
   * @param stored the event as stored
   * @param start new start, null when not given
   * @param frequency its frequency
   * @param interval its interval
   * @param until its last day, read when no count is given
   * @param count its number of dates, less than 0 to remove its end when no
   *          last day is given
   * @return the repetition, null when no frequency is given
   */
  static EventRecurrence buildRecurrence(Event stored, // NOSONAR the arguments of one call
                                         String start,
                                         String frequency,
                                         Integer interval,
                                         String until,
                                         Integer count) {
    EventRecurrence given = buildRecurrence(frequency, interval, until, count);
    if (given == null) {
      return null;
    }
    EventRecurrence completed =
                              Utils.getRecurrenceGivenAgain(stored,
                                                            ChangeNotice.toEventDate(start, stored.isAllDay(), false),
                                                            given.getFrequency(),
                                                            interval == null ? 0 : interval,
                                                            given.getUntil(),
                                                            count == null ? 0 : count);
    return completed == null ? given : completed;
  }

  /**
   * Builds a repetition from the simple arguments of a call.
   *
   * @param frequency its frequency
   * @param interval its interval, 1 when not given
   * @param until its last day, read when no count is given
   * @param count its number of dates
   * @return the repetition, null when no frequency is given
   */
  static EventRecurrence buildRecurrence(String frequency, Integer interval, String until, Integer count) {
    if (StringUtils.isBlank(frequency)) {
      return null;
    }
    EventRecurrenceFrequency recurrenceFrequency = EventRecurrenceFrequency.valueOf(frequency.trim().toUpperCase());
    EventRecurrence recurrence = new EventRecurrence();
    recurrence.setFrequency(recurrenceFrequency);
    recurrence.setInterval(interval == null || interval <= 0 ? 1 : interval);
    recurrence.setType(toRecurrenceType(recurrenceFrequency));
    if (count != null && count > 0) {
      recurrence.setCount(count);
    } else if (StringUtils.isNotBlank(until)) {
      recurrence.setUntil(LocalDate.parse(until.trim().substring(0, 10)));
    }
    return recurrence;
  }

  /**
   * @param frequency a repetition's frequency
   * @return the type it shows as, CUSTOM for hourly, minutely and secondly
   */
  private static EventRecurrenceType toRecurrenceType(EventRecurrenceFrequency frequency) {
    return switch (frequency) {
      case DAILY -> EventRecurrenceType.DAILY;
      case WEEKLY -> EventRecurrenceType.WEEKLY;
      case MONTHLY -> EventRecurrenceType.MONTHLY;
      case YEARLY -> EventRecurrenceType.YEARLY;
      default -> EventRecurrenceType.CUSTOM;
    };
  }

  // Parse a "<number> <MINUTE|HOUR|DAY|WEEK>" reminder string into an EventReminder for the given user.
  private EventReminder parseReminder(String reminder, long userIdentityId) {
    if (StringUtils.isBlank(reminder)) {
      throw new IllegalArgumentException("Empty reminder, expected '<number> <MINUTE|HOUR|DAY|WEEK>'");
    }
    String[] parts = reminder.trim().split("\\s+");
    if (parts.length != 2) {
      throw new IllegalArgumentException("Invalid reminder '%s', expected '<number> <MINUTE|HOUR|DAY|WEEK>'".formatted(reminder));
    }
    int before = Integer.parseInt(parts[0]);
    ReminderPeriodType periodType = ReminderPeriodType.valueOf(parts[1].toUpperCase());
    return new EventReminder(userIdentityId, before, periodType);
  }

  // Load an event's current attendees as EventAttendee list (empty when none), used for conflict computation.
  private List<EventAttendee> getExistingEventAttendees(long eventId) {
    EventAttendeeList attendeeList = agendaEventAttendeeService.getEventAttendees(eventId);
    return attendeeList == null || attendeeList.getEventAttendees() == null ? Collections.emptyList()
                                                                            : attendeeList.getEventAttendees();
  }

  // Map an EventDateOption to its DTO with vote count and voter usernames.
  private DatePollOptionModel toDatePollOptionModel(EventDateOption option) {
    List<String> voters = option.getVoters() == null ? Collections.emptyList()
                                                      : option.getVoters()
                                                              .stream()
                                                              .map(identityManager::getIdentity)
                                                              .filter(Objects::nonNull)
                                                              .filter(Identity::isUser)
                                                              .map(Identity::getRemoteId)
                                                              .toList();
    return new DatePollOptionModel(option.getId(),
                                   formatDate(Date.from(option.getStart().toInstant())),
                                   formatDate(Date.from(option.getEnd().toInstant())),
                                   option.isAllDay(),
                                   option.isSelected(),
                                   voters.size(),
                                   voters);
  }

  // Build a TimeBlockModel (RFC3339 start/end) from two ZonedDateTime bounds.
  private TimeBlockModel toTimeBlock(ZonedDateTime start, ZonedDateTime end) {
    return new TimeBlockModel(formatDate(Date.from(start.toInstant())), formatDate(Date.from(end.toInstant())));
  }

  /**
   * @param event an event already returned to the current user
   * @return the date whose attendees and conference are told: for a series
   *         found by a search, the one it shows, which may have its own; the
   *         event itself otherwise
   */
  private static Event getShownDate(Event event) {
    return event instanceof EventSearchResult result && result.getShownDate() != null ? result.getShownDate() : event;
  }

  /**
   * @param events events already returned to the current user
   * @return the identifiers under which the attendees and conferences of the
   *         dates they show are read
   */
  private static List<Long> getShownContentEventIds(List<? extends Event> events) {
    return Utils.getShownContentEventIds(events.stream().map(AgendaEventMcpTool::getShownDate).toList());
  }

  /**
   * The answers of the events a listing returns, their conferences read once
   * for all of them.
   *
   * @param events events already returned to the current user
   * @param readAttendees attendees already read for these events
   * @return the models, in the order of the events
   */
  private List<AgendaEventModel> toAgendaEventModels(List<? extends Event> events,
                                                     Map<Long, EventAttendeeList> readAttendees) {
    Map<Long, List<EventConference>> readConferences =
        agendaEventConferenceService.getEventConferencesByEventIds(getShownContentEventIds(events));
    return events.stream()
                 .map(event -> toAgendaEventModel(event, readAttendees, readConferences))
                 .filter(Objects::nonNull)
                 .toList();
  }

  private AgendaEventModel toAgendaEventModel(Event event) {
    return toAgendaEventModel(event, Collections.emptyMap(), Collections.emptyMap());
  }

  @SneakyThrows
  private AgendaEventModel toAgendaEventModel(Event event,
                                              Map<Long, EventAttendeeList> readAttendees,
                                              Map<Long, List<EventConference>> readConferences) {
    Event shownDate = getShownDate(event);
    List<EventAttendee> shownAttendees = getShownAttendees(shownDate, readAttendees);
    List<AgendaEventAttendeeModel> eventAttendees = toAttendeeModels(shownAttendees);
    long currentIdentityId = getCurrentUserIdentityId();
    // Each attendee is shown once, so the current user's entry is their answer
    EventAttendeeResponse userAnswer = shownAttendees.stream()
                                                     .filter(attendee -> attendee.getIdentityId() == currentIdentityId)
                                                     .map(EventAttendee::getResponse)
                                                     .findFirst()
                                                     .orElse(null);
    return new AgendaEventModel(event.getId(),
                                event.getParentId(),
                                getCalendarSpaceId(event.getCalendarId()),
                                event.isMasked() ? CalendarFeedIcsWriter.BUSY_SUMMARY : event.getSummary(),
                                event.getDescription(),
                                formatDate(Date.from(event.getStart()
                                                          .toInstant())),
                                formatDate(Date.from(event.getEnd()
                                                          .toInstant())),
                                event.getLocation(),
                                getUrl(event),
                                getConferenceUrl(shownDate, readConferences),
                                event.isAllDay(),
                                eventAttendees,
                                userAnswer,
                                getUserModel(event.getCreatorId()),
                                null,
                                isEffectivelyOpen(event),
                                null,
                                null,
                                null,
                                null);
  }

  /**
   * Fills the capacity limit and the seats of the date a read of one event
   * shows, as the event page does: the counts of its row, or of a series at
   * the date its answers are read at, and the reader's place on its waiting
   * list. A masked event shows none. Left to the reads of one event, which
   * make one more query each.
   *
   * @param model the model of the event
   * @param event the event read, a stored row
   */
  private void fillSeats(AgendaEventModel model, Event event) {
    if (event.isMasked()) {
      return;
    }
    Integer capacity = event.getCapacity();
    model.setCapacity(capacity == null || capacity <= 0 ? null : capacity);
    try {
      EventSeatCounts seatCounts = agendaEventAttendeeService.getSeatCounts(event.getId(), null, getCurrentUserIdentityId());
      model.setAcceptedCount(seatCounts.acceptedCount());
      model.setWaitingCount(seatCounts.waitingCount());
      model.setWaitingListPosition(seatCounts.waitingListPosition());
    } catch (ObjectNotFoundException e) {
      // The event was deleted since it was read: it shows no seat
    }
  }

  /**
   * Every event this tool serves was read by its own id, so it has a row of its
   * own and answers with its own value: a series, a standalone event, or a date
   * individually modified, which may carry a value of its own since US06. A
   * computed occurrence has no id to be read by and never reaches here, so
   * there is no parent to climb to — the same value the REST entity puts on the
   * wire for a stored event, so that one event never lists as open here and
   * locked there.
   *
   * @param event {@link Event} as stored
   * @return whether that event is open to the members of its space
   */
  private boolean isEffectivelyOpen(Event event) {
    return Boolean.TRUE.equals(event.getOpen());
  }

  private List<EventAttendee> toEventAttendees(List<String> attendeeUsernames, boolean includeCurrentUser) {
    List<EventAttendee> attendees = CollectionUtils.isEmpty(attendeeUsernames) ?
                                                                               Collections.emptyList() :
                                                                               attendeeUsernames.stream()
                                                                                                .map(identityManager::getOrCreateUserIdentity)
                                                                                                .filter(Objects::nonNull)
                                                                                                .map(i -> new EventAttendee(0l,
                                                                                                                            i.getIdentityId(),
                                                                                                                            EventAttendeeResponse.NEEDS_ACTION))
                                                                                                .toList();
    attendees = new ArrayList<>(attendees);
    if (includeCurrentUser) {
      attendees.add(new EventAttendee(0l,
                                      getCurrentUserIdentityId(),
                                      EventAttendeeResponse.ACCEPTED));
    }
    return attendees;
  }

  /**
   * Resolve the space id owning the given calendar, degrading gracefully to 0 when the owner identity is missing,
   * deleted, or its space can no longer be resolved (stale pretty name / space-deletion race). This method backs
   * {@link #toAgendaEventModel(Event)}, which every read/list tool funnels through, so a null space must not NPE and
   * break the whole listing.
   *
   * @param calendarId the calendar id whose owning space id is looked up
   * @return the owning space id, or 0 when it cannot be resolved
   */
  private long getCalendarSpaceId(long calendarId) {
    Calendar agendaCalendar = agendaCalendarService.getCalendarById(calendarId);
    long ownerIdentityId = agendaCalendar.getOwnerId();
    Identity ownerIdentity = identityManager.getIdentity(ownerIdentityId);
    if (ownerIdentity == null || ownerIdentity.isDeleted()) {
      return 0l;
    } else {
      Space space = spaceService.getSpaceByPrettyName(ownerIdentity.getRemoteId());
      if (space == null) {
        return 0l;
      }
      return space.getSpaceId();
    }
  }

  /**
   * Whether the caller named a space, by id or by name.
   *
   * @param spaceId the space id, or null or 0 for none
   * @param spaceName the space name, or blank for none
   * @return true when a space is named
   */
  private boolean isSpaceGiven(Long spaceId, String spaceName) {
    return (spaceId != null && spaceId != 0) || StringUtils.isNotBlank(spaceName);
  }

  private long getSpaceCalendarId(long spaceId) throws ObjectNotFoundException {
    Space space = spaceService.getSpaceById(spaceId);
    if (space == null) {
      throw new ObjectNotFoundException("Space with id %s not found".formatted(spaceId));
    }
    Identity ownerIdentity = identityManager.getOrCreateSpaceIdentity(space.getPrettyName());
    Calendar agendaCalendar = agendaCalendarService.getOrCreateCalendarByOwnerId(ownerIdentity.getIdentityId());
    return agendaCalendar.getId();
  }

  // Resolve the target space id from an explicit space_id or a space name. Every event must belong to a space, so a
  // clear, actionable error (listing the user's spaces) is raised when neither an id nor a resolvable name is given.
  private long resolveSpaceId(Long spaceId, String spaceName) {
    if (spaceId != null && spaceId != 0) {
      return spaceId;
    }
    if (StringUtils.isNotBlank(spaceName)) {
      Space space = findUserSpaceByName(spaceName.trim());
      if (space != null) {
        return space.getSpaceId();
      }
      throw new IllegalArgumentException("Space '%s' wasn't found among the spaces you belong to. %s".formatted(spaceName.trim(),
                                                                                                               mySpacesHint()));
    }
    throw new IllegalArgumentException("An event must belong to a space. Please tell me which space to use. %s".formatted(mySpacesHint()));
  }

  // Find one of the current user's member spaces by pretty name or (case-insensitive) display name.
  private Space findUserSpaceByName(String spaceName) {
    Space space = spaceService.getSpaceByPrettyName(spaceName);
    if (space != null && spaceService.isMember(space, getCurrentUserName())) {
      return space;
    }
    for (Space memberSpace : listUserSpaces(100)) {
      if (StringUtils.equalsIgnoreCase(memberSpace.getDisplayName(), spaceName)
          || StringUtils.equalsIgnoreCase(memberSpace.getPrettyName(), spaceName)) {
        return memberSpace;
      }
    }
    return null;
  }

  // Short hint listing up to 10 of the current user's spaces to guide the model/user toward picking one.
  private String mySpacesHint() {
    List<Space> spaces = listUserSpaces(10);
    if (spaces.isEmpty()) {
      return "You don't seem to be a member of any space yet.";
    }
    return "You're a member of: " + String.join(", ", spaces.stream().map(Space::getDisplayName).toList()) + ".";
  }

  // Load up to 'limit' of the current user's member spaces.
  @SneakyThrows
  private List<Space> listUserSpaces(int limit) {
    ListAccess<Space> memberSpaces = spaceService.getMemberSpaces(getCurrentUserName());
    if (memberSpaces == null) {
      return Collections.emptyList();
    }
    int size = memberSpaces.getSize();
    if (size <= 0) {
      return Collections.emptyList();
    }
    return Arrays.asList(memberSpaces.load(0, Math.min(size, limit)));
  }

  // Verify the current user is allowed to create events in the given space (REDACT permission on the space).
  private void checkSpaceCreatePermission(long spaceId) throws IllegalAccessException {
    if (!userAcl.hasPermission(SpaceAclPlugin.OBJECT_TYPE,
                               String.valueOf(spaceId),
                               SpaceAclPlugin.REDACT_PERMISSION_TYPE,
                               getCurrentUserAclIdentity())) {
      throw new IllegalAccessException(MSG_USER_NOT_ALLOWED_TO_CREATE_EVENT.formatted(spaceId));
    }
  }

  /**
   * Tells whether the owner of a calendar is one of the given identities. An
   * event belongs to the space that owns its calendar, and an event that only
   * invites the space belongs to its own calendar's owner, so the scoped
   * search keeps an event only when this holds.
   *
   * @param calendarId the calendar the event is in
   * @param ownerIds the owner identity ids to match, or null to match any
   * @return true when {@code ownerIds} is null, or the calendar exists and its
   *         owner is one of them
   */
  private boolean isOwnedByOneOf(long calendarId, List<Long> ownerIds) {
    if (ownerIds == null) {
      return true;
    }
    Calendar calendar = agendaCalendarService.getCalendarById(calendarId);
    return calendar != null && ownerIds.contains(calendar.getOwnerId());
  }

  /**
   * Resolves space ids to the identity ids of the spaces the current user can
   * view, dropping a missing or unviewable space.
   *
   * @param spaceIds the space ids
   * @return the identity ids of the spaces that resolved, possibly empty
   */
  private List<Long> getSpaceIdentityIds(List<Long> spaceIds) {
    if (CollectionUtils.isEmpty(spaceIds)) {
      return Collections.emptyList();
    }
    List<String> spaceIdsString = spaceIds.stream().map(String::valueOf).toList();
    return SpaceUtils.getSpaceIdentityIds(getCurrentUserName(), spaceIdsString).stream().map(Long::valueOf).toList();
  }

  private long getSpaceIdentityId(long spaceId) {
    Space space = spaceService.getSpaceById(spaceId);
    Identity spaceIdentity = identityManager.getOrCreateSpaceIdentity(space.getPrettyName());
    return spaceIdentity.getIdentityId();
  }

  private String getConferenceUrl(Event event, Map<Long, List<EventConference>> readConferences) {
    if (event.isMasked()) {
      // Withheld with the rest of the content (EXO-90357)
      return null;
    }
    long eventId = isComputedOccurrence(event) ? event.getParentId() : event.getId();
    List<EventConference> eventConferences = readConferences.get(eventId);
    if (eventConferences == null) {
      eventConferences = agendaEventConferenceService.getEventConferences(eventId);
    }
    if (CollectionUtils.isEmpty(eventConferences)) {
      return null;
    } else {
      return eventConferences.stream()
                             .map(EventConference::getUrl)
                             .filter(StringUtils::isNotBlank)
                             .findFirst()
                             .orElse(null);
    }
  }

  /**
   * The link that opens an event in the agenda. A date of a series without a
   * row of its own has no id, so its link names the series and the date; any
   * other event is opened by its id. A series found by a search opens at the
   * date the search shows.
   *
   * @param event a single event, a series, a date of a series, or a search
   *          result
   * @return the absolute link
   * @throws ObjectNotFoundException when no link can be built for the event
   */
  private String getUrl(Event event) throws ObjectNotFoundException {
    if (event instanceof EventSearchResult result && result.getShownDate() != null) {
      return getUrl(result.getShownDate());
    } else if (!isComputedOccurrence(event)) {
      return getUrl(event.getId());
    } else if (event.getOccurrence() == null || event.getOccurrence().getId() == null) {
      return getUrl(event.getParentId());
    } else {
      return NotificationUtils.getEventURL(event, event.getOccurrence().getId());
    }
  }

  /**
   * @param eventId the id of a stored event
   * @return its absolute permanent link
   * @throws ObjectNotFoundException when no link can be built for the event
   */
  private String getUrl(long eventId) throws ObjectNotFoundException {
    return "%s%s".formatted(CommonsUtils.getCurrentDomain(),
                            permanentLinkService.getLink(new PermanentLinkObject(AgendaEventPermanentLinkPlugin.OBJECT_TYPE,
                                                                                 String.valueOf(eventId))));
  }

  private List<AgendaEventAttendeeModel> getEventAttendees(Event event) {
    return toAttendeeModels(getShownAttendees(event, Collections.emptyMap()));
  }

  /**
   * The attendees an event shows, each once, as the event page shows them: a
   * computed date the rows valid at that date, a series read as a whole each
   * attendee with the answer valid at the date its answers are read at, and
   * an event or the row of a date its own rows. A user may hold several rows
   * of a series, each over a range of its dates.
   *
   * @param event the event read, or a search hit
   * @param readAttendees attendees already read, keyed by event identifier. A
   *          series found by a search is read from them; a series read as an
   *          event is always read again here, as is an event the map doesn't
   *          hold
   * @return its attendees, none for a masked event
   */
  private List<EventAttendee> getShownAttendees(Event event, Map<Long, EventAttendeeList> readAttendees) {
    if (event == null || event.isMasked()) {
      // A masked event (EXO-90357) names nobody: who attends is content
      return Collections.emptyList();
    }
    boolean computedOccurrence = isComputedOccurrence(event);
    long eventId = computedOccurrence ? event.getParentId() : event.getId();
    EventAttendeeList eventAttendeeList = readAttendees.get(eventId);
    // A search hit carries no recurrence, only whether it is a series
    boolean seriesHit = event instanceof EventSearchResult hit && hit.isRecurrent();
    try {
      if (!computedOccurrence && (seriesHit || event.getRecurrence() != null)) {
        return seriesHit && eventAttendeeList != null
            ? agendaEventAttendeeService.getSeriesAttendees(eventId, eventAttendeeList.getEventAttendees())
            : agendaEventAttendeeService.getSeriesAttendees(eventId);
      }
    } catch (ObjectNotFoundException e) {
      // The series was deleted since it was read
      return Collections.emptyList();
    }
    if (eventAttendeeList == null) {
      eventAttendeeList = agendaEventAttendeeService.getEventAttendees(eventId);
    }
    if (eventAttendeeList == null || CollectionUtils.isEmpty(eventAttendeeList.getEventAttendees())) {
      return Collections.emptyList();
    } else if (computedOccurrence && event.getOccurrence() != null && event.getOccurrence().getId() != null) {
      return eventAttendeeList.getEventAttendees(event.getOccurrence().getId().withZoneSameInstant(ZoneOffset.UTC));
    } else {
      return eventAttendeeList.getEventAttendees();
    }
  }

  private List<AgendaEventAttendeeModel> toAttendeeModels(List<EventAttendee> attendees) {
    return attendees.stream()
                    .map(eat -> new AgendaEventAttendeeModel(getUserModel(eat.getIdentityId()),
                                                             getSpaceModel(eat.getIdentityId()),
                                                             eat.getResponse()))
                    .toList();
  }

  private List<EventReminder> getDefaultUserEventReminders() {
    long identityId = getCurrentUserIdentityId();
    AgendaUserSettings agendaUserSettings = agendaUserSettingsService.getAgendaUserSettings(identityId);
    List<EventReminderParameter> reminderParameters = agendaUserSettings.getReminders();
    if (reminderParameters != null && !reminderParameters.isEmpty()) {
      return reminderParameters.stream()
                               .map(reminderParameter -> new EventReminder(identityId,
                                                                           reminderParameter.getBefore(),
                                                                           reminderParameter.getBeforePeriodType()))
                               .toList();
    } else {
      return Collections.emptyList();
    }
  }

  private boolean isComputedOccurrence(Event event) {
    return event.getId() == 0 && event.getParentId() > 0;
  }

  private UserModel getUserModel(long identityId) {
    if (identityId == 0) {
      return null;
    } else {
      Locale locale = getCurrentUserLocale();
      Identity userIdentity = identityManager.getIdentity(identityId);
      if (userIdentity == null || !userIdentity.isUser()) {
        return null;
      } else {
        return toUserModel(identityManager,
                           profilePropertyService,
                           userAcl,
                           translationService,
                           portalConfigService,
                           userIdentity.getRemoteId(),
                           getCurrentUserName(),
                           locale,
                           false);
      }
    }
  }

  private SpaceModel getSpaceModel(long identityId) {
    if (identityId == 0) {
      return null;
    } else {
      Identity spaceIdentity = identityManager.getIdentity(identityId);
      if (spaceIdentity == null || !spaceIdentity.isSpace()) {
        return null;
      } else {
        return toSpaceModel(spaceService,
                            spaceService.getSpaceByPrettyName(spaceIdentity.getRemoteId()),
                            getCurrentUserName());
      }
    }
  }

  /**
   * Maps one clash to its wire shape.
   *
   * @param conflict the clash computed by the service
   * @return the model handed to the caller
   */
  private ScheduleConflictGroupModel toScheduleConflictGroupModel(ScheduleConflict conflict) {
    return new ScheduleConflictGroupModel(formatDate(Date.from(conflict.getStart().toInstant())),
                                          formatDate(Date.from(conflict.getEnd().toInstant())),
                                          conflict.getEvents()
                                                  .stream()
                                                  .map(this::toScheduleConflictEventModel)
                                                  .toList());
  }

  /**
   * Maps one event of a clash to its wire shape.
   * <p>
   * A materialised occurrence of a recurring series carries no id of its own,
   * so the id published here is the series', and the occurrence is identified
   * by its date. That pair is exactly what the write tools that act on a single
   * occurrence expect. The link opens that date. An occurrence with a row of its
   * own is named by that row's id alone, as the other tools list it: the write
   * tools read an occurrence date as one of the series they are given.
   *
   * @param conflictEvent one event of a clash, with the caller's answer to it
   * @return the model handed to the caller
   */
  @SneakyThrows
  private ScheduleConflictEventModel toScheduleConflictEventModel(ScheduleConflictEvent conflictEvent) {
    Event event = conflictEvent.getEvent();
    boolean computed = isComputedOccurrence(event);
    return new ScheduleConflictEventModel(computed ? event.getParentId() : event.getId(),
                                          computed && event.getOccurrence() != null && event.getOccurrence().getId() != null ?
                                                                                                                             formatDate(Date.from(event.getOccurrence()
                                                                                                                                                       .getId()
                                                                                                                                                       .toInstant())) :
                                                                                                                             null,
                                          event.getSummary(),
                                          formatDate(Date.from(event.getStart().toInstant())),
                                          formatDate(Date.from(event.getEnd().toInstant())),
                                          event.isAllDay(),
                                          getUrl(event),
                                          getCalendarSpaceId(event.getCalendarId()),
                                          conflictEvent.isCreatedByUser(),
                                          conflictEvent.getResponse());
  }

  private ZonedDateTime toZonedDateTime(String dateString) {
    return AgendaDateUtils.parseRFC3339ToZonedDateTime(dateString, TIMEZONE);
  }

  private long getCurrentUserIdentityId() {
    return identityManager.getOrCreateUserIdentity(getCurrentUserName()).getIdentityId();
  }

}
