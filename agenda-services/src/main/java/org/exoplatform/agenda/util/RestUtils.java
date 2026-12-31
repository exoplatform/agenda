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
import java.util.*;
import java.util.stream.Collectors;

import javax.ws.rs.core.UriInfo;

import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.StringUtils;

import org.exoplatform.agenda.exception.AgendaException;
import org.exoplatform.agenda.exception.AgendaExceptionType;
import org.exoplatform.agenda.model.*;
import org.exoplatform.agenda.model.Calendar;
import org.exoplatform.agenda.plugin.AgendaGuestUserIdentityProvider;
import org.exoplatform.agenda.rest.model.*;
import org.exoplatform.agenda.service.*;
import org.exoplatform.commons.exception.ObjectNotFoundException;
import org.exoplatform.commons.utils.CommonsUtils;
import org.exoplatform.container.PortalContainer;
import org.exoplatform.services.security.ConversationState;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.identity.provider.OrganizationIdentityProvider;
import org.exoplatform.social.core.manager.IdentityManager;
import org.exoplatform.social.metadata.MetadataService;
import org.exoplatform.social.metadata.model.MetadataItem;
import org.exoplatform.social.metadata.model.MetadataObject;
import org.exoplatform.social.rest.entity.IdentityEntity;

import static org.exoplatform.agenda.util.Utils.EVENT_METADATA_KEY;
import static org.exoplatform.agenda.util.Utils.EVENT_METADATA_NAME;

public class RestUtils {

  private static MetadataService metadataService;

  private RestUtils() {
  }

  public static final String getCurrentUser() {
    return ConversationState.getCurrent().getIdentity().getUserId();
  }

  public static final Identity getCurrentUserIdentity(IdentityManager identityManager) {
    String currentUser = getCurrentUser();
    return identityManager.getOrCreateIdentity(OrganizationIdentityProvider.NAME, currentUser);
  }

  public static final long getCurrentUserIdentityId(IdentityManager identityManager) {
    String currentUser = getCurrentUser();
    Identity identity = identityManager.getOrCreateIdentity(OrganizationIdentityProvider.NAME, currentUser);
    return identity == null ? 0 : Long.parseLong(identity.getId());
  }

  public static String getBaseRestURI() {
    return getBasePortalURI() + "/" + PortalContainer.getCurrentRestContextName();
  }

  public static String getBasePortalURI() {
    return "/" + PortalContainer.getCurrentPortalContainerName();
  }

  /**
   * A participant given by an e-mail address that the platform recognises, and
   * that the client typed rather than read back from the server, is invited as
   * the user whose address it is, never as a guest from outside the platform
   * (eXIP 7.3.0.21, US06), when the user who saves is not an external user:
   * an external user is told no owner, so the address stays a guest's. A guest already invited comes back with the id of
   * its identity and stays one: a save never turns them into someone else. A
   * user given twice, picked and typed, is invited once.
   *
   * @param attendees the participants of a write, changed in place
   * @param identityManager resolves the ids given
   * @param attendeeService resolves an address to its user
   * @param callerIdentityId the identity of the user who saves: an external
   *          user resolves no address
   * @throws IllegalStateException when the user directory cannot be read: the
   *           write fails rather than invite a platform user as a guest
   */
  public static void resolveTypedAddresses(List<EventAttendeeEntity> attendees,
                                           IdentityManager identityManager,
                                           AgendaEventAttendeeService attendeeService,
                                           long callerIdentityId) {
    if (attendees == null || attendees.isEmpty()) {
      return;
    }
    // The people given otherwise, by the id or the provider and remote id the
    // client sent: a user picked in the suggester has no id yet
    Set<String> givenKeys = new HashSet<>();
    for (EventAttendeeEntity attendee : attendees) {
      IdentityEntity identity = attendee == null ? null : attendee.getIdentity();
      if (identity != null && !AgendaGuestUserIdentityProvider.NAME.equals(identity.getProviderId())) {
        if (StringUtils.isNumeric(identity.getId())) {
          givenKeys.add(identity.getId());
        }
        givenKeys.add(identity.getProviderId() + ":" + identity.getRemoteId());
      }
    }
    Iterator<EventAttendeeEntity> iterator = attendees.iterator();
    while (iterator.hasNext()) {
      IdentityEntity identity = Optional.ofNullable(iterator.next()).map(EventAttendeeEntity::getIdentity).orElse(null);
      if (identity == null || !AgendaGuestUserIdentityProvider.NAME.equals(identity.getProviderId())
          || StringUtils.isBlank(identity.getRemoteId()) || namesAnIdentity(identity.getId(), identityManager)) {
        continue;
      }
      Identity user = attendeeService.getUserIdentityByEmail(identity.getRemoteId(), callerIdentityId);
      if (user == null) {
        continue;
      }
      String userKey = user.getProviderId() + ":" + user.getRemoteId();
      if (givenKeys.contains(user.getId()) || !givenKeys.add(userKey)) {
        iterator.remove();
        continue;
      }
      givenKeys.add(user.getId());
      identity.setId(user.getId());
      identity.setProviderId(user.getProviderId());
      identity.setRemoteId(user.getRemoteId());
    }
  }

  /**
   * @return whether the id is the technical id of an identity: a participant
   *         read from the server, rather than typed
   */
  private static boolean namesAnIdentity(String identityId, IdentityManager identityManager) {
    return StringUtils.isNumeric(identityId) && identityManager.getIdentity(identityId) != null;
  }

  public static String getIdentityId(IdentityEntity identityEntity, IdentityManager identityManager) {
    if (identityEntity == null) {
      return null;
    }
    String identityIdString = identityEntity.getId();
    String remoteId = identityEntity.getRemoteId();
    String providerId = identityEntity.getProviderId();

    if (StringUtils.isNotBlank(identityIdString)) {
      Identity identity = identityManager.getIdentity(identityIdString);
      if (identity == null) {
        // Wrong id, attempt with remoteId and providerId
        identityIdString = null;
      }
    }
    if (StringUtils.isBlank(identityIdString) && StringUtils.isNotBlank(remoteId) && StringUtils.isNotBlank(providerId)) {
      Identity identity = identityManager.getOrCreateIdentity(providerId, remoteId);
      if (identity != null) {
        identityIdString = identity.getId();
      }
    }
    return identityIdString;
  }

  public static Integer getIntegerValue(UriInfo uriInfo, String name) {
    String value = getQueryParam(uriInfo, name);
    if (value == null)
      return null;
    try {
      return Integer.parseInt(value);
    } catch (NumberFormatException e) {
      return null;
    }
  }

  public static String getQueryParam(UriInfo uriInfo, String name) {
    return uriInfo.getQueryParameters().getFirst(name);
  }

  public static Event createEventEntity(IdentityManager identityManager,
                                        AgendaCalendarService agendaCalendarService,
                                        AgendaEventService agendaEventService,
                                        AgendaEventAttendeeService agendaEventAttendeeService,
                                        EventEntity eventEntity,
                                        long userIdentityId,
                                        String timeZoneId,
                                        boolean confirmClose) throws AgendaException,
                                                              IllegalAccessException {
    checkCalendar(identityManager, agendaCalendarService, eventEntity);

    cleanupAttachedEntitiesIds(eventEntity);

    resolveTypedAddresses(eventEntity.getAttendees(), identityManager, agendaEventAttendeeService, userIdentityId);
    List<EventAttendeeEntity> attendeeEntities = eventEntity.getAttendees();
    List<EventAttendee> attendees = null;
    if (attendeeEntities != null && !attendeeEntities.isEmpty()) {
      attendees = new ArrayList<>();
      for (EventAttendeeEntity attendeeEntity : attendeeEntities) {
        IdentityEntity attendeeIdentity = attendeeEntity.getIdentity();
        String attendeeIdString = RestUtils.getIdentityId(attendeeIdentity, identityManager);
        if (StringUtils.isBlank(attendeeIdString)) {
          throw new AgendaException(AgendaExceptionType.ATTENDEE_IDENTITY_NOT_FOUND);
        }
        attendeeIdentity.setId(attendeeIdString);
        attendees.add(RestEntityBuilder.toEventAttendee(identityManager, eventEntity.getId(), attendeeEntity));
      }
    }

    List<EventReminderEntity> reminderEntities = eventEntity.getReminders();
    List<EventReminder> reminders = null;
    if (reminderEntities != null && !reminderEntities.isEmpty()) {
      reminders = new ArrayList<>();
      for (EventReminderEntity reminderEntity : reminderEntities) {
        reminders.add(RestEntityBuilder.toEventReminder(eventEntity.getId(), reminderEntity));
      }
    }

    RemoteEvent remoteEvent = getRemoteEvent(eventEntity, userIdentityId);

    String userTimeZoneId = timeZoneId == null ? eventEntity.getTimeZoneId() : timeZoneId;
    ZoneId userTimeZone = userTimeZoneId == null ? ZoneOffset.UTC : ZoneId.of(userTimeZoneId);

    List<EventDateOptionEntity> dateOptionEntities = eventEntity.getDateOptions();
    List<EventDateOption> dateOptions = dateOptionEntities == null ? Collections.emptyList()
                                                                   : dateOptionEntities.stream()
                                                                                       .map(dateOptionEntity -> RestEntityBuilder.toEventDateOption(dateOptionEntity,
                                                                                                                                                    userTimeZone))
                                                                                       .collect(Collectors.toList());

    return agendaEventService.createEvent(RestEntityBuilder.toEvent(eventEntity),
                                          attendees,
                                          eventEntity.getConferences(),
                                          reminders,
                                          dateOptions,
                                          remoteEvent,
                                          eventEntity.isSendInvitation(),
                                          confirmClose,
                                          userIdentityId);
  }

  /**
   * Splits a recurring event as a "this and upcoming" body asks. A participant
   * the body adds is resolved as an attendee of a new event is, an email
   * guest's identity being created. One it removes is resolved among the
   * attendees of the series only, by its identity's provider and remote ids,
   * or by its identity id; a removal that matches none of them is ignored,
   * and never creates an identity.
   *
   * @param identityManager {@link IdentityManager} service instance
   * @param agendaEventService {@link AgendaEventService} service instance
   * @param agendaEventAttendeeService {@link AgendaEventAttendeeService}
   *          service instance
   * @param seriesId the recurring event split
   * @param splitEntity the body
   * @param timeZoneId the zone the user read the series in, which the body
   *          was written in (see {@link EventSplit#readZone()}); a body
   *          without a zone is read in it and keeps the series' zone; null
   *          when unknown
   * @param confirmClose whether the user confirmed closing the event while
   *          people are waiting
   * @param userIdentityId who is splitting
   * @return the continuing series
   * @throws AgendaException when the series does not exist, or an attendee
   *           added or the continuation is invalid
   * @throws IllegalAccessException when the user may not split the series
   */
  public static Event splitEvent(IdentityManager identityManager,
                                 AgendaEventService agendaEventService,
                                 AgendaEventAttendeeService agendaEventAttendeeService,
                                 long seriesId,
                                 EventSplitEntity splitEntity,
                                 String timeZoneId,
                                 boolean confirmClose,
                                 long userIdentityId) throws AgendaException, IllegalAccessException {
    EventEntity eventEntity = splitEntity.getEvent();
    if (eventEntity == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_MANDATORY);
    }
    List<EventReminder> reminders = null;
    if (eventEntity.getReminders() != null) {
      reminders = new ArrayList<>();
      for (EventReminderEntity reminderEntity : eventEntity.getReminders()) {
        reminders.add(RestEntityBuilder.toEventReminder(seriesId, reminderEntity));
      }
    }
    List<Long> addedIdentityIds = new ArrayList<>();
    resolveTypedAddresses(splitEntity.getAddedAttendees(), identityManager, agendaEventAttendeeService, userIdentityId);
    if (splitEntity.getAddedAttendees() != null) {
      for (EventAttendeeEntity attendeeEntity : splitEntity.getAddedAttendees()) {
        IdentityEntity attendeeIdentity = attendeeEntity.getIdentity();
        String attendeeIdString = RestUtils.getIdentityId(attendeeIdentity, identityManager);
        if (StringUtils.isBlank(attendeeIdString)) {
          throw new AgendaException(AgendaExceptionType.ATTENDEE_IDENTITY_NOT_FOUND);
        }
        attendeeIdentity.setId(attendeeIdString);
        addedIdentityIds.add(RestEntityBuilder.toEventAttendee(identityManager, seriesId, attendeeEntity).getIdentityId());
      }
    }
    Set<Long> removedIdentityIds = removedIdentityIds(identityManager,
                                                      agendaEventAttendeeService,
                                                      seriesId,
                                                      splitEntity.getRemovedAttendees());
    ZonedDateTime splitFrom = StringUtils.isBlank(splitEntity.getSplitFrom()) ? null
                                                                              : AgendaDateUtils.parseRFC3339ToZonedDateTime(splitEntity.getSplitFrom(),
                                                                                                                            ZoneOffset.UTC);
    boolean givesNoZone = StringUtils.isBlank(eventEntity.getTimeZoneId());
    if (givesNoZone) {
      // Its dates, if any, are read in the zone the series was read in
      eventEntity.setTimeZoneId(StringUtils.isBlank(timeZoneId) ? ZoneOffset.UTC.getId() : timeZoneId);
    }
    Event event = RestEntityBuilder.toEvent(eventEntity);
    if (givesNoZone) {
      // No zone chosen: the continuation keeps the series' own
      event.setTimeZoneId(null);
    }
    return agendaEventService.splitEvent(seriesId,
                                         new EventSplit(event,
                                                        eventEntity.getConferences(),
                                                        reminders,
                                                        addedIdentityIds,
                                                        removedIdentityIds,
                                                        StringUtils.isBlank(timeZoneId) ? null : ZoneId.of(timeZoneId)),
                                         splitFrom,
                                         splitEntity.isSendInvitation(),
                                         confirmClose,
                                         userIdentityId);
  }

  /**
   * @return the identities of the series' attendees the removals designate,
   *         read by id, which never creates one
   */
  private static Set<Long> removedIdentityIds(IdentityManager identityManager,
                                              AgendaEventAttendeeService agendaEventAttendeeService,
                                              long seriesId,
                                              List<EventAttendeeEntity> removedAttendees) {
    if (removedAttendees == null || removedAttendees.isEmpty()) {
      return Collections.emptySet();
    }
    Map<Long, Identity> attendeeIdentities = new HashMap<>();
    for (EventAttendee attendee : agendaEventAttendeeService.getEventAttendees(seriesId).getEventAttendees()) {
      attendeeIdentities.computeIfAbsent(attendee.getIdentityId(), identityManager::getIdentity);
    }
    Set<Long> removedIdentityIds = new HashSet<>();
    for (EventAttendeeEntity removedAttendee : removedAttendees) {
      IdentityEntity removedIdentity = removedAttendee.getIdentity();
      if (removedIdentity == null) {
        continue;
      }
      attendeeIdentities.entrySet()
                        .stream()
                        .filter(attendee -> designates(removedIdentity, attendee.getKey(), attendee.getValue()))
                        .findFirst()
                        .ifPresent(attendee -> removedIdentityIds.add(attendee.getKey()));
    }
    return removedIdentityIds;
  }

  private static boolean designates(IdentityEntity removedIdentity, long attendeeIdentityId, Identity attendeeIdentity) {
    if (StringUtils.isNotBlank(removedIdentity.getProviderId()) && StringUtils.isNotBlank(removedIdentity.getRemoteId())) {
      return attendeeIdentity != null && removedIdentity.getProviderId().equals(attendeeIdentity.getProviderId())
          && removedIdentity.getRemoteId().equals(attendeeIdentity.getRemoteId());
    }
    return String.valueOf(attendeeIdentityId).equals(removedIdentity.getId());
  }

  /**
   * Resolves the destination calendar of an event to create. See
   * {@link #checkCalendar(IdentityManager, AgendaCalendarService, EventEntity, Event)}
   * for the resolution rules — this creation variant has no stored event to
   * preserve.
   *
   * @param identityManager {@link IdentityManager} service instance
   * @param agendaCalendarService {@link AgendaCalendarService} service
   *          instance
   * @param eventEntity the event payload received from the client, mutated in
   *          place
   * @throws AgendaException when no destination calendar can be resolved
   */
  public static void checkCalendar(IdentityManager identityManager,
                                   AgendaCalendarService agendaCalendarService,
                                   EventEntity eventEntity) throws AgendaException {
    checkCalendar(identityManager, agendaCalendarService, eventEntity, null);
  }

  /**
   * Resolves the destination calendar of an event and rebuilds the payload's
   * calendar block from the <b>stored</b> calendar row — never from
   * client-supplied data. Resolution rules, in order:
   * <ol>
   * <li>an explicit {@code calendar.id} designates the stored calendar it
   * points to, provided the payload's owner (when sent) matches that stored
   * row's owner — this is what lets an event be filed into any of the owner's
   * calendars instead of always the first one;</li>
   * <li>an owner differing from the row designated by {@code calendar.id}
   * means the client changed the destination owner while round-tripping the
   * old calendar id (the historical space-change flow): the owner wins and
   * resolves to its default calendar;</li>
   * <li>on update, a payload whose owner matches the stored event's calendar
   * owner — or that carries no destination at all — preserves the event's
   * stored calendar instead of snapping it back to the owner's default;</li>
   * <li>otherwise the owner's default calendar is lazily resolved as
   * before.</li>
   * </ol>
   * No ACL decision is made here: the service layer re-derives the owner from
   * the stored calendar row and enforces permissions on it, so a forged owner
   * block in the payload can never widen access.
   *
   * @param identityManager {@link IdentityManager} service instance
   * @param agendaCalendarService {@link AgendaCalendarService} service
   *          instance
   * @param eventEntity the event payload received from the client, mutated in
   *          place
   * @param storedEvent the currently stored event when updating, else
   *          {@code null}
   * @throws AgendaException when no destination calendar can be resolved
   */
  public static void checkCalendar(IdentityManager identityManager,
                                   AgendaCalendarService agendaCalendarService,
                                   EventEntity eventEntity,
                                   Event storedEvent) throws AgendaException {
    CalendarEntity payloadCalendar = eventEntity.getCalendar();
    long requestedCalendarId = payloadCalendar == null ? 0 : payloadCalendar.getId();
    IdentityEntity identityEntity = payloadCalendar == null ? null : payloadCalendar.getOwner();

    Long ownerId = null;
    if (identityEntity != null) {
      String ownerIdString = RestUtils.getIdentityId(identityEntity, identityManager);
      if (StringUtils.isNotBlank(ownerIdString)) {
        identityEntity.setId(ownerIdString);
        ownerId = Long.parseLong(ownerIdString);
      } else if (requestedCalendarId <= 0 && storedEvent == null) {
        throw new AgendaException(AgendaExceptionType.CALENDAR_OWNER_NOT_FOUND);
      }
    }

    Calendar calendar = null;
    if (requestedCalendarId > 0) {
      Calendar requestedCalendar = agendaCalendarService.getCalendarById(requestedCalendarId);
      if (requestedCalendar == null || requestedCalendar.isDeleted()) {
        throw new AgendaException(AgendaExceptionType.CALENDAR_NOT_FOUND);
      }
      if (ownerId == null || requestedCalendar.getOwnerId() == ownerId) {
        calendar = requestedCalendar;
      }
      // else: the owner was changed while the old calendar id was
      // round-tripped, fall through to owner-based resolution
    }
    if (calendar == null && storedEvent != null) {
      Calendar storedCalendar = agendaCalendarService.getCalendarById(storedEvent.getCalendarId());
      if (storedCalendar != null && !storedCalendar.isDeleted()
          && (ownerId == null || storedCalendar.getOwnerId() == ownerId)) {
        calendar = storedCalendar;
      }
    }
    if (calendar == null) {
      if (ownerId == null) {
        throw new AgendaException(AgendaExceptionType.CALENDAR_OWNER_NOT_FOUND);
      }
      calendar = agendaCalendarService.getOrCreateCalendarByOwnerId(ownerId);
    }
    if (calendar == null) {
      throw new AgendaException(AgendaExceptionType.CALENDAR_NOT_FOUND);
    }
    // Rebuild the payload's calendar block from trusted data only: the stored
    // calendar row and its owner identity — whatever the client sent in this
    // block (forged owner, title...) is discarded here
    Identity calendarOwnerIdentity = identityManager.getIdentity(String.valueOf(calendar.getOwnerId()));
    if (calendarOwnerIdentity == null) {
      throw new AgendaException(AgendaExceptionType.CALENDAR_OWNER_NOT_FOUND);
    }
    IdentityEntity ownerIdentityEntity = new IdentityEntity();
    ownerIdentityEntity.setId(calendarOwnerIdentity.getId());
    ownerIdentityEntity.setProviderId(calendarOwnerIdentity.getProviderId());
    ownerIdentityEntity.setRemoteId(calendarOwnerIdentity.getRemoteId());
    CalendarEntity resolvedCalendarEntity = new CalendarEntity();
    resolvedCalendarEntity.setId(calendar.getId());
    resolvedCalendarEntity.setOwner(ownerIdentityEntity);
    resolvedCalendarEntity.setSystem(calendar.isSystem());
    eventEntity.setCalendar(resolvedCalendarEntity);
  }

  public static EventEntity getEventByIdAndUser(IdentityManager identityManager,
                                                AgendaCalendarService agendaCalendarService,
                                                AgendaEventService agendaEventService,
                                                AgendaRemoteEventService agendaRemoteEventService,
                                                AgendaEventDatePollService agendaEventDatePollService,
                                                AgendaEventReminderService agendaEventReminderService,
                                                AgendaEventConferenceService agendaEventConferenceService,
                                                AgendaEventAttendeeService agendaEventAttendeeService,
                                                long eventId,
                                                boolean firstOccurrence,
                                                long identityId,
                                                ZonedDateTime occurrenceId,
                                                ZoneId userTimeZone,
                                                List<String> expandProperties) throws IllegalAccessException {
    Event event = agendaEventService.getEventById(eventId, userTimeZone, identityId);
    if (event.getRecurrence() != null && firstOccurrence) {
      LocalDate occurrencesFromDate = event.getStart().toLocalTime().isAfter(ZonedDateTime.now().toLocalTime()) ? LocalDate.from(ZonedDateTime.now()) : LocalDate.from(ZonedDateTime.now()).plusDays(1);
      List<Event> occurrences = Utils.getOccurrences(event, occurrencesFromDate, null, 1);
      if (CollectionUtils.isNotEmpty(occurrences)) {
        event = occurrences.get(0);
        occurrenceId = event.getOccurrence().getId();
      }
    }
    return getEventEntity(identityManager,
                          agendaCalendarService,
                          agendaEventService,
                          agendaRemoteEventService,
                          agendaEventDatePollService,
                          agendaEventReminderService,
                          agendaEventConferenceService,
                          agendaEventAttendeeService,
                          event,
                          occurrenceId,
                          userTimeZone,
                          expandProperties);
  }

  public static EventEntity getEventEntity(IdentityManager identityManager,
                                           AgendaCalendarService agendaCalendarService,
                                           AgendaEventService agendaEventService,
                                           AgendaRemoteEventService agendaRemoteEventService,
                                           AgendaEventDatePollService agendaEventDatePollService,
                                           AgendaEventReminderService agendaEventReminderService,
                                           AgendaEventConferenceService agendaEventConferenceService,
                                           AgendaEventAttendeeService agendaEventAttendeeService,
                                           Event event,
                                           ZonedDateTime occurrenceId,
                                           ZoneId userTimeZone,
                                           List<String> expandProperties) {
    return getEventEntity(identityManager,
                          agendaCalendarService,
                          agendaEventService,
                          agendaRemoteEventService,
                          agendaEventDatePollService,
                          agendaEventReminderService,
                          agendaEventConferenceService,
                          agendaEventAttendeeService,
                          event,
                          occurrenceId,
                          userTimeZone,
                          expandProperties,
                          Collections.emptyMap(),
                          new HashMap<>(),
                          new HashMap<>());
  }

  /**
   * Builds the answer of one event of a list from what was read once for the
   * whole list; what the maps don't hold is read for this event.
   *
   * @param identityManager identity manager
   * @param agendaCalendarService calendar service
   * @param agendaEventService event service
   * @param agendaRemoteEventService remote event service
   * @param agendaEventDatePollService date poll service
   * @param agendaEventReminderService reminder service
   * @param agendaEventConferenceService conference service
   * @param agendaEventAttendeeService attendee service
   * @param event event already returned to the reader
   * @param occurrenceId date of the occurrence shown, <code>null</code> when
   *          the event is not one
   * @param userTimeZone time zone of the reader
   * @param expandProperties properties to fill
   * @param readAttendees attendees already read, keyed by event identifier
   * @param readConferences conferences already read, keyed the same way, to
   *          which those read here for the event are added; those of its
   *          series, filled with <code>parentAll</code>, are read for each event
   * @param readRemoteEvents the reader's remote events already read, keyed by
   *          event identifier, to which the ones read here are added
   * @return the answer, <code>null</code> for no event
   */
  public static EventEntity getEventEntity(IdentityManager identityManager,
                                           AgendaCalendarService agendaCalendarService,
                                           AgendaEventService agendaEventService,
                                           AgendaRemoteEventService agendaRemoteEventService,
                                           AgendaEventDatePollService agendaEventDatePollService,
                                           AgendaEventReminderService agendaEventReminderService,
                                           AgendaEventConferenceService agendaEventConferenceService,
                                           AgendaEventAttendeeService agendaEventAttendeeService,
                                           Event event,
                                           ZonedDateTime occurrenceId,
                                           ZoneId userTimeZone,
                                           List<String> expandProperties,
                                           Map<Long, EventAttendeeList> readAttendees,
                                           Map<Long, List<EventConference>> readConferences,
                                           Map<Long, RemoteEvent> readRemoteEvents) {
    if (event == null) {
      return null;
    } else {
      if (userTimeZone == null) {
        if (event.getTimeZoneId() == null) {
          userTimeZone = ZoneOffset.UTC;
        } else {
          userTimeZone = event.getTimeZoneId();
        }
      }
      EventEntity eventEntity = RestEntityBuilder.fromEvent(agendaCalendarService,
                                                            agendaEventService,
                                                            identityManager,
                                                            event,
                                                            userTimeZone);

      Long objectId = eventEntity.getParent() != null ? eventEntity.getParent().getId() : eventEntity.getId();
      MetadataObject metadataObject = new MetadataObject(EVENT_METADATA_NAME, String.valueOf(objectId));
      List<MetadataItem> metadataItems = getMetadataService().getMetadataItemsByMetadataAndObject(EVENT_METADATA_KEY, metadataObject);
      if (CollectionUtils.isNotEmpty(metadataItems)) {
        MetadataItem metadataItem = metadataItems.getFirst();
        eventEntity.setParameters(metadataItem.getProperties());
      }

      long userIdentityId = RestUtils.getCurrentUserIdentityId(identityManager);
      if (expandProperties.contains("all") || expandProperties.contains("attendees")) {
        fillAttendees(identityManager, agendaEventAttendeeService, eventEntity, occurrenceId, 0, readAttendees);
      } else if (expandProperties.contains("response")) {
        fillAttendees(identityManager, agendaEventAttendeeService, eventEntity, occurrenceId, userIdentityId, readAttendees);
      }
      if (expandProperties.contains("all") || expandProperties.contains("conferences")) {
        fillConferences(agendaEventConferenceService, eventEntity, readConferences);
      }
      if (expandProperties.contains("all") || expandProperties.contains("reminders")) {
        fillReminders(agendaEventReminderService, eventEntity, userIdentityId);
      }
      if (expandProperties.contains("all") || expandProperties.contains("dateOptions")) {
        fillDateOptions(agendaEventDatePollService, eventEntity, userTimeZone);
      }
      fillRemoteEvent(agendaRemoteEventService, eventEntity, userIdentityId, readRemoteEvents);
      boolean isComputedOccurrence = isComputedOccurrence(eventEntity);
      EventEntity parentEventEntity = eventEntity.getParent();
      if (parentEventEntity != null) {
        fillRemoteEvent(agendaRemoteEventService, parentEventEntity, userIdentityId, readRemoteEvents);

        if (expandProperties.contains("parentAll")) {
          if (!isComputedOccurrence) {
            boolean isEventAttendee = agendaEventAttendeeService.isEventAttendee(parentEventEntity.getId(), userIdentityId);
            boolean canUpdateEvent = isEventAttendee && eventEntity.getAcl().isCanEdit();
            parentEventEntity.setAcl(new EventPermission(canUpdateEvent, isEventAttendee, canUpdateEvent && eventEntity.getAcl().isCanMove()));
          }
          // The parent is the object an answer given for the whole series acts
          // on, and what the calendar connectors then copy to the user's
          // connected account. Left with no conferences it reached them
          // stripped of the event's visio link, so the copy in Google or in
          // Outlook carried no way back to the meeting. Filled outside the
          // occurrence guard above, because the occurrence the answer is given
          // from is a computed one — id 0, no row of its own — far more often
          // than it is an exceptional one.
          fillConferences(agendaEventConferenceService, parentEventEntity);
        }
      }
      if (isComputedOccurrence) {
        cleanupAttachedEntitiesIds(eventEntity);
      }
      return eventEntity;
    }
  }

  public static EventSearchResultEntity getEventSearchResultEntity(IdentityManager identityManager,
                                                                   AgendaCalendarService agendaCalendarService,
                                                                   AgendaEventService agendaEventService,
                                                                   AgendaRemoteEventService agendaRemoteEventService,
                                                                   AgendaEventDatePollService agendaEventDatePollService,
                                                                   AgendaEventReminderService agendaEventReminderService,
                                                                   AgendaEventConferenceService agendaEventConferenceService,
                                                                   AgendaEventAttendeeService agendaEventAttendeeService,
                                                                   EventSearchResult eventSearchResult,
                                                                   ZonedDateTime occurrenceId,
                                                                   ZoneId userTimeZone,
                                                                   List<String> expandProperties) {
    return getEventSearchResultEntity(identityManager,
                                      agendaCalendarService,
                                      agendaEventService,
                                      agendaRemoteEventService,
                                      agendaEventDatePollService,
                                      agendaEventReminderService,
                                      agendaEventConferenceService,
                                      agendaEventAttendeeService,
                                      eventSearchResult,
                                      occurrenceId,
                                      userTimeZone,
                                      expandProperties,
                                      Collections.emptyMap(),
                                      new HashMap<>(),
                                      new HashMap<>());
  }

  /**
   * Builds the answer of one search result from what was read once for the
   * whole list; what the maps don't hold is read for this result.
   *
   * @param identityManager identity manager
   * @param agendaCalendarService calendar service
   * @param agendaEventService event service
   * @param agendaRemoteEventService remote event service
   * @param agendaEventDatePollService date poll service
   * @param agendaEventReminderService reminder service
   * @param agendaEventConferenceService conference service
   * @param agendaEventAttendeeService attendee service
   * @param eventSearchResult result already returned to the reader
   * @param occurrenceId date of the occurrence shown, <code>null</code> when
   *          the result is not one
   * @param userTimeZone time zone of the reader
   * @param expandProperties properties to fill
   * @param readAttendees attendees already read, keyed by event identifier
   * @param readConferences conferences already read, keyed the same way, to
   *          which the ones read here are added
   * @param readRemoteEvents the reader's remote events already read, keyed by
   *          event identifier, to which the ones read here are added
   * @return the answer, <code>null</code> for no result
   */
  public static EventSearchResultEntity getEventSearchResultEntity(IdentityManager identityManager,
                                                                   AgendaCalendarService agendaCalendarService,
                                                                   AgendaEventService agendaEventService,
                                                                   AgendaRemoteEventService agendaRemoteEventService,
                                                                   AgendaEventDatePollService agendaEventDatePollService,
                                                                   AgendaEventReminderService agendaEventReminderService,
                                                                   AgendaEventConferenceService agendaEventConferenceService,
                                                                   AgendaEventAttendeeService agendaEventAttendeeService,
                                                                   EventSearchResult eventSearchResult,
                                                                   ZonedDateTime occurrenceId,
                                                                   ZoneId userTimeZone,
                                                                   List<String> expandProperties,
                                                                   Map<Long, EventAttendeeList> readAttendees,
                                                                   Map<Long, List<EventConference>> readConferences,
                                                                   Map<Long, RemoteEvent> readRemoteEvents) {
    if (eventSearchResult == null) {
      return null;
    } else {
      EventSearchResultEntity eventSearchResultEntity = RestEntityBuilder.fromSearchEvent(agendaCalendarService,
                                                                                          agendaEventService,
                                                                                          identityManager,
                                                                                          eventSearchResult,
                                                                                          userTimeZone);

      if (eventSearchResult.isSeriesMasked()) {
        // What follows is read by the id of the series, which the reader sees
        // as busy time only, even when the date shown is not masked
        return eventSearchResultEntity;
      }
      long userIdentityId = RestUtils.getCurrentUserIdentityId(identityManager);
      if (expandProperties.contains("all") || expandProperties.contains("attendees")) {
        fillAttendees(identityManager, agendaEventAttendeeService, eventSearchResultEntity, occurrenceId, 0, readAttendees);
      } else if (expandProperties.contains("response")) {
        fillAttendees(identityManager, agendaEventAttendeeService, eventSearchResultEntity, occurrenceId, userIdentityId, readAttendees);
      }
      if (expandProperties.contains("all") || expandProperties.contains("conferences")) {
        fillConferences(agendaEventConferenceService, eventSearchResultEntity, readConferences);
      }
      if (expandProperties.contains("all") || expandProperties.contains("reminders")) {
        fillReminders(agendaEventReminderService, eventSearchResultEntity, userIdentityId);
      }
      if (expandProperties.contains("all") || expandProperties.contains("dateOptions")) {
        fillDateOptions(agendaEventDatePollService, eventSearchResultEntity, userTimeZone);
      }
      fillRemoteEvent(agendaRemoteEventService, eventSearchResultEntity, userIdentityId, readRemoteEvents);
      if (eventSearchResultEntity.getParent() != null) {
        fillRemoteEvent(agendaRemoteEventService, eventSearchResultEntity.getParent(), userIdentityId, readRemoteEvents);
      }
      if (isComputedOccurrence(eventSearchResultEntity)) {
        cleanupAttachedEntitiesIds(eventSearchResultEntity);
      }
      return eventSearchResultEntity;
    }
  }

  /**
   * Fills the attendees of an event entity, from the rows already read for the
   * page when they hold the event.
   *
   * @param identityManager identity manager
   * @param agendaEventAttendeeService attendee service, asked for an event the
   *          read rows don't hold
   * @param eventEntity the entity to fill
   * @param occurrenceId date of the occurrence shown, <code>null</code> when
   *          the event is not one
   * @param attendeesByParentEventId attendees of the series already filled
   * @param userIdentityId the only attendee to show, 0 for all of them
   * @param readAttendees attendees already read, keyed by event identifier
   */
  public static void fillAttendees(IdentityManager identityManager,
                                   AgendaEventAttendeeService agendaEventAttendeeService,
                                   EventEntity eventEntity,
                                   ZonedDateTime occurrenceId,
                                   Map<Long, EventAttendeeList> attendeesByParentEventId,
                                   long userIdentityId,
                                   Map<Long, EventAttendeeList> readAttendees) {
    if (eventEntity.isMasked()) {
      // A masked event (EXO-90357) shows its time and nothing else: none of
      // what the fills read again by identifier reaches the reader
      return;
    }
    boolean computedOccurrence = isComputedOccurrence(eventEntity);
    long eventId = computedOccurrence ? eventEntity.getParent().getId()
                                      : eventEntity.getId();
    if (computedOccurrence && attendeesByParentEventId.containsKey(eventId)) {
      EventAttendeeList eventAttendeeList = attendeesByParentEventId.get(eventId);
      List<EventAttendee> eventAttendees = eventAttendeeList.getEventAttendees(occurrenceId);
      eventEntity.setAttendees(eventAttendees.stream()
                                             .map(eventAttendee -> RestEntityBuilder.fromEventAttendee(identityManager,
                                                                                                       eventAttendee))
                                             .collect(Collectors.toList()));
    } else {
      EventAttendeeList eventAttendeeList = fillAttendees(identityManager,
                                                          agendaEventAttendeeService,
                                                          eventEntity,
                                                          occurrenceId,
                                                          userIdentityId,
                                                          readAttendees);
      if (eventEntity.getRecurrence() != null) {
        attendeesByParentEventId.put(eventId, eventAttendeeList);
      }
    }
  }

  private static EventAttendeeList fillAttendees(IdentityManager identityManager,
                                                 AgendaEventAttendeeService agendaEventAttendeeService,
                                                 EventEntity eventEntity,
                                                 ZonedDateTime occurrenceId,
                                                 long userIdentityId,
                                                 Map<Long, EventAttendeeList> readAttendees) {
    if (eventEntity.isMasked()) {
      return EventAttendeeList.EMPTY_ATTENDEE_LIST;
    }
    boolean computedOccurrence = isComputedOccurrence(eventEntity);
    long eventId = computedOccurrence ? eventEntity.getParent().getId()
                                      : eventEntity.getId();
    EventAttendeeList eventAttendeeList = readAttendees.get(eventId);
    boolean rowsRead = eventAttendeeList != null;
    if (!rowsRead) {
      eventAttendeeList = agendaEventAttendeeService.getEventAttendees(eventId);
    }
    // A series read with no date shows each attendee once, with the answer
    // valid at the date its answers are read at, not a row per range
    boolean seriesAsAWhole = occurrenceId == null && !computedOccurrence && eventEntity.getRecurrence() != null;
    try {
      if (userIdentityId > 0) {
        EventAttendee eventAttendee;
        if (!seriesAsAWhole) {
          eventAttendee = eventAttendeeList.getEventAttendee(userIdentityId, occurrenceId);
        } else if (rowsRead) {
          eventAttendee = agendaEventAttendeeService.getSeriesAttendees(eventId,
                                                                        eventAttendeeList.getEventAttendees(userIdentityId))
                                                    .stream()
                                                    .findFirst()
                                                    .orElse(null);
        } else {
          eventAttendee = agendaEventAttendeeService.getSeriesAttendee(eventId, userIdentityId);
        }
        if (eventAttendee == null) {
          eventEntity.setAttendees(Collections.emptyList());
        } else {
          eventEntity.setAttendees(Collections.singletonList(RestEntityBuilder.fromEventAttendee(identityManager,
                                                                                                 eventAttendee)));
        }
      } else {
        List<EventAttendee> eventAttendees;
        if (!seriesAsAWhole) {
          eventAttendees = eventAttendeeList.getEventAttendees(occurrenceId);
        } else if (rowsRead) {
          eventAttendees = agendaEventAttendeeService.getSeriesAttendees(eventId, eventAttendeeList.getEventAttendees());
        } else {
          eventAttendees = agendaEventAttendeeService.getSeriesAttendees(eventId);
        }
        eventEntity.setAttendees(eventAttendees.stream()
                                               .map(eventAttendee -> RestEntityBuilder.fromEventAttendee(identityManager,
                                                                                                         eventAttendee))
                                               .collect(Collectors.toList()));
      }
    } catch (ObjectNotFoundException e) {
      // The series was deleted since it was read
      eventEntity.setAttendees(Collections.emptyList());
    }
    return eventAttendeeList;
  }

  /**
   * Fills the seats of the date an event entity shows, on a detail read: a
   * computed date is counted on its series at that date, an event or the row
   * of a date on its own rows, and a series read with no date at the date its
   * answers are read at. A masked event shows none.
   *
   * @param agendaEventAttendeeService the attendee service
   * @param eventEntity the entity read
   * @param userIdentityId the reader, whose rank on the waiting list is filled
   * @throws ObjectNotFoundException when the event was deleted since it was
   *           read
   */
  public static void fillSeatCounts(AgendaEventAttendeeService agendaEventAttendeeService,
                                    EventEntity eventEntity,
                                    long userIdentityId) throws ObjectNotFoundException {
    if (eventEntity.isMasked()) {
      return;
    }
    EventSeatCounts seatCounts;
    if (isComputedOccurrence(eventEntity)) {
      seatCounts = agendaEventAttendeeService.getSeatCounts(eventEntity.getParent().getId(),
                                                            AgendaDateUtils.parseRFC3339ToZonedDateTime(eventEntity.getOccurrence()
                                                                                                                   .getId(),
                                                                                                        ZoneOffset.UTC),
                                                            userIdentityId);
    } else {
      seatCounts = agendaEventAttendeeService.getSeatCounts(eventEntity.getId(), null, userIdentityId);
    }
    eventEntity.setAcceptedCount(seatCounts.acceptedCount());
    eventEntity.setWaitingCount(seatCounts.waitingCount());
    eventEntity.setWaitingListPosition(seatCounts.waitingListPosition());
  }

  public static void fillConferences(AgendaEventConferenceService agendaEventConferenceService,
                                     EventEntity eventEntity,
                                     Map<Long, List<EventConference>> conferencesByParentEventId) {
    if (eventEntity.isMasked()) {
      return;
    }
    long eventId = isComputedOccurrence(eventEntity) ? eventEntity.getParent().getId()
                                                     : eventEntity.getId();
    if (conferencesByParentEventId.containsKey(eventId)) {
      eventEntity.setConferences(conferencesByParentEventId.get(eventId));
    } else {
      fillConferences(agendaEventConferenceService, eventEntity);
      conferencesByParentEventId.put(eventId, eventEntity.getConferences());
    }
  }

  private static void fillConferences(AgendaEventConferenceService agendaEventConferenceService,
                                      EventEntity eventEntity) {
    if (eventEntity.isMasked()) {
      return;
    }
    long eventId = isComputedOccurrence(eventEntity) ? eventEntity.getParent().getId()
                                                     : eventEntity.getId();
    List<EventConference> eventConferences = agendaEventConferenceService.getEventConferences(eventId);
    eventEntity.setConferences(eventConferences);
  }

  public static void fillReminders(AgendaEventReminderService agendaEventReminderService,
                                   EventEntity eventEntity,
                                   long userIdentityId,
                                   Map<Long, List<EventReminder>> remindersByParentEventId) {
    if (eventEntity.isMasked()) {
      return;
    }
    long eventId = isComputedOccurrence(eventEntity) ? eventEntity.getParent().getId()
                                                     : eventEntity.getId();
    if (remindersByParentEventId.containsKey(eventId)) {
      List<EventReminder> reminders = remindersByParentEventId.get(eventId);
      ZonedDateTime occurrenceId =
                                 AgendaDateUtils.parseRFC3339ToZonedDateTime(eventEntity.getOccurrence().getId(), ZoneOffset.UTC);
      reminders = reminders.stream()
                           .filter(reminder -> (reminder.getFromOccurrenceId() == null
                               || reminder.getFromOccurrenceId().isEqual(occurrenceId)
                               || reminder.getFromOccurrenceId().isBefore(occurrenceId))
                               && (reminder.getUntilOccurrenceId() == null
                                   || reminder.getUntilOccurrenceId().isAfter(occurrenceId)))
                           .collect(Collectors.toList());
      eventEntity.setReminders(reminders.stream().map(RestEntityBuilder::fromEventReminder).collect(Collectors.toList()));
    } else {
      fillReminders(agendaEventReminderService, eventEntity, userIdentityId);
      remindersByParentEventId.put(eventId,
                                   eventEntity.getReminders()
                                              .stream()
                                              .map(reminderEntity -> RestEntityBuilder.toEventReminder(eventId, reminderEntity))
                                              .collect(Collectors.toList()));
    }
  }

  public static void fillDateOptions(AgendaEventDatePollService agendaEventDatePollService,
                                     EventEntity eventEntity,
                                     ZoneId userTimeZone,
                                     Map<Long, List<EventDateOptionEntity>> dateOptionsByParentEventId) {
    if (eventEntity.isMasked()) {
      return;
    }
    long eventId = isComputedOccurrence(eventEntity) ? eventEntity.getParent().getId()
                                                     : eventEntity.getId();
    if (dateOptionsByParentEventId.containsKey(eventId)) {
      eventEntity.setDateOptions(dateOptionsByParentEventId.get(eventId));
    } else {
      fillDateOptions(agendaEventDatePollService, eventEntity, userTimeZone);
      dateOptionsByParentEventId.put(eventId, eventEntity.getDateOptions());
    }
  }

  public static void fillRemoteEvent(AgendaRemoteEventService agendaRemoteEventService,
                                     EventEntity eventEntity,
                                     long userIdentityId,
                                     Map<Long, RemoteEvent> remoteEventByParentEventId) {
    if (isComputedOccurrence(eventEntity)) {
      return;
    }

    long eventId = eventEntity.getId();
    RemoteEvent remoteEvent = null;
    if (remoteEventByParentEventId.containsKey(eventId)) {
      remoteEvent = remoteEventByParentEventId.get(eventId);
    } else {
      remoteEvent = agendaRemoteEventService.findRemoteEvent(eventId, userIdentityId);
      remoteEventByParentEventId.put(eventId, remoteEvent);
    }
    if (remoteEvent != null) {
      eventEntity.setRemoteId(remoteEvent.getRemoteId());
      eventEntity.setRemoteProviderId(remoteEvent.getRemoteProviderId());
      eventEntity.setRemoteProviderName(remoteEvent.getRemoteProviderName());
    }
  }

  public static RemoteEvent getRemoteEvent(EventEntity eventEntity, long userIdentityId) {
    return new RemoteEvent(0l,
                           eventEntity.getId(),
                           userIdentityId,
                           eventEntity.getRemoteId(),
                           eventEntity.getRemoteProviderId(),
                           eventEntity.getRemoteProviderName());

  }

  public static void fillReminders(AgendaEventReminderService agendaEventReminderService,
                                   EventEntity eventEntity,
                                   long userIdentityId) {
    if (eventEntity.isMasked()) {
      return;
    }
    boolean computedOccurrence = isComputedOccurrence(eventEntity);
    long eventId = computedOccurrence ? eventEntity.getParent().getId()
                                      : eventEntity.getId();
    List<EventReminder> reminders = agendaEventReminderService.getEventReminders(eventId, userIdentityId);
    if (computedOccurrence) {
      ZonedDateTime occurrenceId =
                                 AgendaDateUtils.parseRFC3339ToZonedDateTime(eventEntity.getOccurrence().getId(), ZoneOffset.UTC);
      reminders = reminders.stream()
                           .filter(reminder -> (reminder.getFromOccurrenceId() == null
                               || reminder.getFromOccurrenceId().isEqual(occurrenceId)
                               || reminder.getFromOccurrenceId().isBefore(occurrenceId))
                               && (reminder.getUntilOccurrenceId() == null
                                   || reminder.getUntilOccurrenceId().isAfter(occurrenceId)))
                           .collect(Collectors.toList());
    }
    List<EventReminderEntity> eventReminderEntities = reminders == null ? null
                                                                        : reminders.stream()
                                                                                   .map(RestEntityBuilder::fromEventReminder)
                                                                                   .collect(Collectors.toList());
    eventEntity.setReminders(eventReminderEntities);
  }

  private static void fillDateOptions(AgendaEventDatePollService agendaEventDatePollService,
                                      EventEntity eventEntity,
                                      ZoneId userTimeZone) {
    if (eventEntity.isMasked()) {
      return;
    }
    long eventId = isComputedOccurrence(eventEntity) ? eventEntity.getParent().getId()
                                                     : eventEntity.getId();
    List<EventDateOption> dateOptions = agendaEventDatePollService.getEventDateOptions(eventId, userTimeZone);
    List<EventDateOptionEntity> dateOptionEntities = dateOptions == null ? Collections.emptyList()
                                                                         : dateOptions.stream()
                                                                                      .map(dateOption -> RestEntityBuilder.fromEventDateOption(userTimeZone,
                                                                                                                                               dateOption))
                                                                                      .collect(Collectors.toList());
    eventEntity.setDateOptions(dateOptionEntities);
  }

  public static boolean isComputedOccurrence(EventEntity eventEntity) {
    return eventEntity.getId() == 0 && eventEntity.getParent() != null;
  }

  public static void cleanupAttachedEntitiesIds(EventEntity eventEntity) {
    List<EventAttendeeEntity> attendees = eventEntity.getAttendees();
    if (attendees != null && !attendees.isEmpty()) {
      attendees = attendees.stream().map(attendee -> {
        attendee = attendee.clone();
        attendee.setId(0);
        return attendee;
      }).collect(Collectors.toList());
      eventEntity.setAttendees(attendees);
    }
    List<EventConference> conferences = eventEntity.getConferences();
    if (conferences != null && !conferences.isEmpty()) {
      conferences = conferences.stream().map(conference -> {
        conference = conference.clone();
        conference.setId(0);
        return conference;
      }).collect(Collectors.toList());
      eventEntity.setConferences(conferences);
    }
    List<EventReminderEntity> reminders = eventEntity.getReminders();
    if (reminders != null && !reminders.isEmpty()) {
      reminders = reminders.stream().map(reminder -> {
        reminder = reminder.clone();
        reminder.setId(0);
        return reminder;
      }).collect(Collectors.toList());
      eventEntity.setReminders(reminders);
    }
  }

  private static MetadataService getMetadataService() {
    if (metadataService == null) {
      metadataService = CommonsUtils.getService(MetadataService.class);
    }
    return metadataService;
  }

}
