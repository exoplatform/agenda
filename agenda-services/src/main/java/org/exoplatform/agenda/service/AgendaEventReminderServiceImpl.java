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

import static org.exoplatform.agenda.util.NotificationUtils.AGENDA_REMINDER_NOTIFICATION_PLUGIN;
import static org.exoplatform.agenda.util.NotificationUtils.EVENT_AGENDA_REMINDER;

import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

import org.exoplatform.agenda.constant.EventAccess;
import org.exoplatform.agenda.constant.AgendaEventModificationType;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.exception.AgendaException;
import org.exoplatform.agenda.exception.AgendaExceptionType;
import org.exoplatform.agenda.exception.UncomputableRecurrenceException;
import org.exoplatform.agenda.model.*;
import org.exoplatform.agenda.model.Calendar;
import org.exoplatform.agenda.storage.*;
import org.exoplatform.agenda.util.RecurrenceRules;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.commons.api.notification.NotificationContext;
import org.exoplatform.commons.api.notification.command.NotificationCommand;
import org.exoplatform.commons.api.notification.model.PluginKey;
import org.exoplatform.commons.notification.impl.NotificationContextImpl;
import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.container.xml.ValueParam;
import org.exoplatform.services.listener.ListenerService;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;
import org.exoplatform.social.core.manager.IdentityManager;
import org.exoplatform.social.core.space.spi.SpaceService;

public class AgendaEventReminderServiceImpl implements AgendaEventReminderService {

  private static final Log           LOG                     = ExoLogger.getLogger(AgendaEventReminderServiceImpl.class);

  private AgendaUserSettingsService  agendaUserSettingsService;

  private AgendaEventReminderStorage reminderStorage;

  private AgendaEventStorage         eventStorage;

  private AgendaEventAttendeeStorage attendeeStorage;

  private IdentityManager            identityManager;

  private SpaceService               spaceService;

  private ListenerService            listenerService;

  private AgendaCalendarService agendaCalendarService;

  private AgendaEventService         agendaEventService;

  private long                       reminderComputingPeriod = 2;

  public AgendaEventReminderServiceImpl(AgendaEventReminderStorage reminderStorage,
                                        AgendaEventStorage eventStorage,
                                        AgendaEventAttendeeStorage attendeeStorage,
                                        AgendaUserSettingsService agendaUserSettingsService,
                                        IdentityManager identityManager,
                                        SpaceService spaceService,
                                        ListenerService listenerService,
                                        InitParams initParams) {
    this.agendaUserSettingsService = agendaUserSettingsService;
    this.reminderStorage = reminderStorage;
    this.eventStorage = eventStorage;
    this.attendeeStorage = attendeeStorage;
    this.listenerService = listenerService;
    this.identityManager = identityManager;
    this.spaceService = spaceService;

    ValueParam reminderComputingPeriodParam = initParams.getValueParam("period.computing.days");
    if (reminderComputingPeriodParam != null && reminderComputingPeriodParam.getValue() != null) {
      this.reminderComputingPeriod = Long.parseLong(reminderComputingPeriodParam.getValue());
    }
  }

  @Override
  public List<EventReminder> getEventReminders(long eventId, long userIdentityId) {
    return this.reminderStorage.getEventReminders(eventId, userIdentityId);
  }

  @Override
  public List<EventReminder> getEventReminders(long eventId) {
    return this.reminderStorage.getEventReminders(eventId);
  }

  @Override
  public void saveEventReminders(Event event, List<EventReminder> reminders) {
    long eventId = event.getId();
    boolean isRecurrentEvent = event.getRecurrence() != null;
    boolean isOccurrence = event.getOccurrence() != null && event.getOccurrence().getId() != null;

    if (isOccurrence) {
      ZonedDateTime occurrenceId = event.getOccurrence().getId();
      reminders = reminders.stream()
                           .filter(reminder -> (reminder.getFromOccurrenceId() == null
                               || reminder.getFromOccurrenceId().isEqual(occurrenceId)
                               || reminder.getFromOccurrenceId().isBefore(occurrenceId))
                               && (reminder.getUntilOccurrenceId() == null
                                   || reminder.getUntilOccurrenceId().isAfter(occurrenceId)))
                           .collect(Collectors.toList());
    }
    List<EventReminder> newReminders = reminders == null ? Collections.emptyList() : reminders;
    for (EventReminder eventReminder : newReminders) {
      eventReminder.setEventId(event.getId());
    }

    List<EventReminder> savedReminders = getEventReminders(eventId);
    List<EventReminder> remindersToDelete = new ArrayList<>(savedReminders);
    remindersToDelete.removeAll(newReminders);
    List<EventReminder> remindersToCreate = new ArrayList<>(newReminders);
    remindersToCreate.removeAll(savedReminders);
    List<EventReminder> remindersToUpdate = new ArrayList<>(savedReminders);
    remindersToUpdate.removeAll(remindersToDelete);
    remindersToUpdate.removeAll(remindersToCreate);

    // Update existing reminders computed trigger date
    if (!remindersToUpdate.isEmpty()) {
      for (EventReminder eventReminder : remindersToUpdate) {
        try {
          ZonedDateTime reminderDate = computeReminderDateTime(event, eventReminder);
          eventReminder.setDatetime(reminderDate);
          if (!isRecurrentEvent) {
            eventReminder.setFromOccurrenceId(null);
            eventReminder.setUntilOccurrenceId(null);
          }
          reminderStorage.saveEventReminder(eventReminder);
        } catch (AgendaException e) {
          LOG.warn("Error updating reminder of event with id {}", event.getId(), e);
        }
      }
    }

    // Delete Reminders
    for (EventReminder eventReminder : remindersToDelete) {
      reminderStorage.removeEventReminder(eventReminder.getId());
    }

    // Create new Reminders
    if (!remindersToCreate.isEmpty()) {
      for (EventReminder eventReminder : remindersToCreate) {
        eventReminder = eventReminder.clone();

        try {
          ZonedDateTime reminderDate = computeReminderDateTime(event, eventReminder);
          eventReminder.setDatetime(reminderDate);
          eventReminder.setEventId(eventId);
          if (!isRecurrentEvent) {
            eventReminder.setFromOccurrenceId(null);
            eventReminder.setUntilOccurrenceId(null);
          }
          reminderStorage.saveEventReminder(eventReminder);
        } catch (AgendaException e) {
          LOG.warn("Error creating reminder of event with id {}", event.getId(), e);
        }
      }
    }

    Utils.broadcastEvent(listenerService, "exo.agenda.event.reminders.saved", eventId, 0);
  }

  /**
   * Saves the reminders of the remaining occurrences of a recurrent event.
   * <p>
   * The subscription guard below is unreachable today and deliberately kept:
   * the importer writes every occurrence of a feed as its own singleton and
   * never sets a recurrence, so a subscribed event fails the recurrence test
   * above before reaching it. It guards the coupling, not today's caller — the
   * day a feed's {@code RRULE} is imported as a recurrence instead of being
   * expanded, this path opens, and the read-only contract must not depend on
   * that accident (EXO-90373).
   *
   * @param eventId technical identifier of the recurrent event
   * @param occurrenceId the occurrence the reminders apply from
   * @param reminders the reminders to save, may be null
   * @param identityId identity identifier of the user asking
   * @throws IllegalAccessException when the user may not set them
   * @throws AgendaException when a reminder is invalid
   */
  @Override
  public void saveUpcomingEventReminders(long eventId,
                                         ZonedDateTime occurrenceId,
                                         List<EventReminder> reminders,
                                         long identityId) throws IllegalAccessException, AgendaException {
    Event recurringEvent = eventStorage.getEventById(eventId);
    if (recurringEvent.getRecurrence() == null) {
      throw new IllegalStateException("event is not recurrent");
    }
    checkNotSubscribedByAnotherOwner(recurringEvent, identityId);
    checkNotShareeOnly(recurringEvent, identityId);

    if (reminders == null) {
      reminders = new ArrayList<>();
    } else {
      for (EventReminder eventReminder : reminders) {
        eventReminder.setId(0);
        eventReminder.setEventId(eventId);
        eventReminder.setFromOccurrenceId(occurrenceId);
        eventReminder.setUntilOccurrenceId(null);
      }
      reminders = new ArrayList<>(reminders);
    }

    List<EventReminder> existingReminders = getEventReminders(eventId);
    // Filter on existing reminders that are registered for future events
    // to replace those reminders by the new ones
    existingReminders = existingReminders.stream()
                                         .filter((reminder -> reminder.getFromOccurrenceId() == null
                                             || reminder.getFromOccurrenceId().isBefore(occurrenceId)))
                                         .collect(Collectors.toList());
    for (EventReminder eventReminder : existingReminders) {
      // Apply until date only on reminders before the chosen date
      if (eventReminder.getUntilOccurrenceId() == null
          || eventReminder.getUntilOccurrenceId().isAfter(occurrenceId)) {
        eventReminder.setUntilOccurrenceId(occurrenceId);
      }
    }

    reminders.addAll(existingReminders);
    saveEventReminders(recurringEvent, occurrenceId, reminders, identityId);
  }

  @Override
  public Set<AgendaEventModificationType> saveEventReminders(Event event,
                                                             List<EventReminder> reminders,
                                                             long identityId) throws IllegalAccessException, AgendaException {
    checkNotSubscribedByAnotherOwner(event, identityId);
    return saveEventReminders(event, null, reminders, identityId);
  }

  /**
   * Refuses a reminder on an event a calendar subscription imported for another
   * owner — a space's (EXO-90373).
   * <p>
   * Nobody is invited to such an event: it is a read-only copy of a calendar
   * the space subscribed to, and the whole read-only contract holds for it —
   * no answer, no edit, no reminder. The owner of a personal subscription keeps
   * the reminders their own imported events have carried since EXO-90278. The
   * calendar service is a Kernel component reached on first use; when it cannot
   * be reached nothing is refused, exactly as before this guard.
   *
   * @param event the event a reminder is asked on
   * @param identityId identity identifier of the user asking
   * @throws IllegalAccessException when the event is another owner's imported copy
   */
  private void checkNotSubscribedByAnotherOwner(Event event, long identityId) throws IllegalAccessException {
    if (agendaCalendarService == null) {
      agendaCalendarService = ExoContainerContext.getService(AgendaCalendarService.class);
    }
    if (agendaCalendarService == null) {
      return;
    }
    Calendar calendar = agendaCalendarService.getCalendarById(event.getCalendarId());
    if (calendar != null && calendar.isSubscription() && calendar.getOwnerId() != identityId) {
      throw new IllegalAccessException("Event " + event.getId() + " comes from a calendar subscription of identity "
          + calendar.getOwnerId() + ": user " + identityId + " cannot set a reminder on it");
    }
  }

  /**
   * Replaces how the calendar of an event is read, for the tests; the default
   * resolves the Kernel component on first use.
   *
   * @param agendaCalendarService the calendar service
   */
  public void setAgendaCalendarService(AgendaCalendarService agendaCalendarService) {
    this.agendaCalendarService = agendaCalendarService;
  }

  /**
   * Replaces how an event's access is looked up, for tests: the default
   * resolves the event service from the container on first use.
   *
   * @param agendaEventService the event service
   */
  public void setAgendaEventService(AgendaEventService agendaEventService) {
    this.agendaEventService = agendaEventService;
  }

  /**
   * Refuses a reminder to a user who reads the event only through a calendar
   * share granted for <b>viewing</b> (EXO-90357): the reminder's notification
   * would carry the event's title, which a private event withholds from them,
   * and a view share grants reading, not a place in the event. A share granted
   * for <b>editing</b> ({@link EventAccess#SHARED_EDIT}, EXO-90378) is not
   * refused: an editor writes the calendar's events, sees the private ones in
   * full and so has nothing withheld, and a reminder is per receiver — theirs
   * reaches nobody else. The event service is a Kernel component reached on
   * first use, as the calendar service is below; when it cannot be reached the
   * reminder is refused, never allowed.
   *
   * @param event the event
   * @param identityId identity identifier of the user
   * @throws IllegalAccessException when the user holds a view share and
   *           nothing more
   */
  private void checkNotShareeOnly(Event event, long identityId) throws IllegalAccessException {
    if (agendaEventService == null) {
      agendaEventService = ExoContainerContext.getService(AgendaEventService.class);
    }
    if (agendaEventService == null || agendaEventService.getEventAccess(event, identityId) == EventAccess.SHARED) {
      throw new IllegalAccessException("User " + identityId + " reads event " + event.getId()
          + " through a view calendar share only and cannot set reminders on it");
    }
  }

  @Override
  public void sendReminders() {
    ZonedDateTime currentMinute = ZonedDateTime.now(ZoneOffset.UTC).withNano(0).withSecond(0);
    ZonedDateTime endCurrentMinute = currentMinute.plusMinutes(1);

    List<EventReminder> reminders = reminderStorage.getEventReminders(currentMinute, endCurrentMinute);
    for (EventReminder eventReminder : reminders) {
      try {
        sendDueReminder(eventReminder);
      } catch (UncomputableRecurrenceException e) {
        // A series that can't be read is left out
        RecurrenceRules.reportLeftOut(e);
      }
    }
  }

  private void sendDueReminder(EventReminder eventReminder) {
    Event event = eventStorage.getEventById(eventReminder.getEventId());
    if (event.getParentId() > 0) {
      // A stored date is read with its series, as a read of it: it is left out
      // with a series that can't be read
      eventStorage.getEventById(event.getParentId());
    }
    Calendar calendar = ExoContainerContext.getService(AgendaCalendarService.class).getCalendarById(event.getCalendarId());
    // do not send a reminder notification of the Recurrent parent event.
    // do not send a reminder notification if the calendar is removed!
    if (event.getRecurrence() == null && calendar != null && !calendar.isDeleted()
        && mayStillBeReminded(event, eventReminder.getReceiverId())) {
      sendReminderNotification(eventReminder);
    }
  }

  /**
   * Whether a reminder set earlier may still reach its receiver: their access
   * to the event is read again when it is sent (EXO-90378). A colleague who
   * set it as an editor of a shared calendar and has since been taken back to
   * viewing, or lost the share, reads the event as busy time only or not at
   * all, and the reminder would carry its title. When the event service cannot
   * be reached the reminder is not sent.
   *
   * @param event the event
   * @param receiverId identity identifier of the reminder's receiver
   * @return true when the receiver reads more than busy time
   */
  private boolean mayStillBeReminded(Event event, long receiverId) {
    if (agendaEventService == null) {
      agendaEventService = ExoContainerContext.getService(AgendaEventService.class);
    }
    if (agendaEventService == null) {
      return false;
    }
    EventAccess access = agendaEventService.getEventAccess(event, receiverId);
    return access != EventAccess.SHARED && access != EventAccess.NONE;
  }

  @Override
  public void removeEventReminders(long eventId) {
    reminderStorage.removeEventReminders(eventId);
  }

  @Override
  public void removeUserReminders(long eventId, long identityId) {
    reminderStorage.removeEventReminders(eventId, identityId);
  }

  @Override
  public long getReminderComputingPeriod() {
    return reminderComputingPeriod;
  }

  @Override
  public void setReminderComputingPeriod(long reminderComputingPeriod) {
    this.reminderComputingPeriod = reminderComputingPeriod;
  }

  private Set<AgendaEventModificationType> saveEventReminders(Event event,
                                                              ZonedDateTime fromOccurrenceId,
                                                              List<EventReminder> reminders,
                                                              long identityId) throws IllegalAccessException, AgendaException {
    checkNotShareeOnly(event, identityId);
    long eventId = event.getId();
    boolean isRecurrentEvent = event.getRecurrence() != null;
    if (event.getStatus() == EventStatus.CANCELLED) {
      // Delete all reminders of user when event is not confirmed yet
      reminders = null;
    }
    List<EventReminder> newReminders = reminders == null ? Collections.emptyList() : reminders;
    for (EventReminder eventReminder : newReminders) {
      eventReminder.setEventId(event.getId());
      eventReminder.setReceiverId(identityId);
    }

    List<EventReminder> savedReminders = getEventReminders(eventId, identityId);
    List<EventReminder> remindersToDelete = new ArrayList<>(savedReminders);
    remindersToDelete.removeAll(newReminders);
    List<EventReminder> remindersToCreate = new ArrayList<>(newReminders);
    remindersToCreate.removeAll(savedReminders);
    List<EventReminder> remindersToUpdate = new ArrayList<>(savedReminders);
    remindersToUpdate.removeAll(remindersToDelete);
    remindersToUpdate.removeAll(remindersToCreate);

    // Update existing reminders computed trigger date
    if (!remindersToUpdate.isEmpty()) {
      for (EventReminder eventReminder : remindersToUpdate) {
        try {
          ZonedDateTime reminderDate = computeReminderDateTime(event, eventReminder);
          eventReminder.setDatetime(reminderDate);
          if (!isRecurrentEvent) {
            eventReminder.setFromOccurrenceId(null);
            eventReminder.setUntilOccurrenceId(null);
          }
          reminderStorage.saveEventReminder(eventReminder);
        } catch (AgendaException e) {
          LOG.warn("Error updating reminder of event with id {}", event.getId(), e);
        }
      }
    }

    // Delete Reminders
    for (EventReminder eventReminder : remindersToDelete) {
      reminderStorage.removeEventReminder(eventReminder.getId());
    }

    // Create new Reminders and update old ones
    if (!remindersToCreate.isEmpty()) {
      for (EventReminder eventReminder : remindersToCreate) {
        eventReminder = eventReminder.clone();

        ZonedDateTime reminderDate = computeReminderDateTime(event, eventReminder);
        eventReminder.setId(0);
        eventReminder.setDatetime(reminderDate);
        eventReminder.setReceiverId(identityId);
        eventReminder.setEventId(eventId);
        if (!isRecurrentEvent) {
          eventReminder.setFromOccurrenceId(null);
          eventReminder.setUntilOccurrenceId(null);
        }
        reminderStorage.saveEventReminder(eventReminder);
      }
    }

    Utils.broadcastEvent(listenerService, "exo.agenda.event.reminders.saved", eventId, identityId);

    // Apply modification on exceptional occurrences as well
    if (isRecurrentEvent) {
      saveExceptionalOccurrencesReminders(eventId, fromOccurrenceId, reminders, identityId);
    }

    Set<AgendaEventModificationType> reminderModificationTypes = new HashSet<>();
    if (!remindersToDelete.isEmpty()) {
      reminderModificationTypes.add(AgendaEventModificationType.REMINDER_DELETED);
    }
    if (!remindersToCreate.isEmpty()) {
      reminderModificationTypes.add(AgendaEventModificationType.REMINDER_ADDED);
    }
    return reminderModificationTypes;
  }

  private void saveExceptionalOccurrencesReminders(long eventId,
                                                   ZonedDateTime fromOccurrenceId,
                                                   List<EventReminder> reminders,
                                                   long identityId) throws IllegalAccessException, AgendaException {
    List<Long> exceptionalOccurenceEventIds = eventStorage.getExceptionalOccurenceIds(eventId);
    for (long exceptionalOccurenceEventId : exceptionalOccurenceEventIds) {
      EventAttendeeList eventAttendees = attendeeStorage.getEventAttendees(exceptionalOccurenceEventId);
      if (Utils.isEventAttendee(identityManager, spaceService, identityId, eventAttendees)) {
        Event exceptionalOccurrenceEvent = eventStorage.getEventById(exceptionalOccurenceEventId);
        ZonedDateTime exceptionalOccurrenceId = exceptionalOccurrenceEvent.getOccurrence().getId();
        if (fromOccurrenceId != null && exceptionalOccurrenceId.isBefore(fromOccurrenceId)) {
          continue;
        }

        // Ensure to not erase parent recurrent event reminders
        List<EventReminder> occurrenceReminders = null;
        if (reminders != null && !reminders.isEmpty()) {
          occurrenceReminders = reminders.stream()
                                         .filter(reminder -> (reminder.getFromOccurrenceId() == null
                                             || reminder.getFromOccurrenceId().isEqual(exceptionalOccurrenceId)
                                             || reminder.getFromOccurrenceId().isBefore(exceptionalOccurrenceId))
                                             && (reminder.getUntilOccurrenceId() == null
                                                 || reminder.getUntilOccurrenceId().isAfter(exceptionalOccurrenceId)))
                                         .collect(Collectors.toList());
          occurrenceReminders.forEach(reminder -> reminder.setId(0));
        }
        saveEventReminders(exceptionalOccurrenceEvent, occurrenceReminders, identityId);
      }
    }
  }

  private ZonedDateTime computeReminderDateTime(Event event, EventReminder eventReminder) throws AgendaException {
    if (event.getStatus() != EventStatus.CONFIRMED) {
      return null;
    }
    ZonedDateTime eventStartDate = event.getStart();
    if (eventReminder.getBefore() < 0 || eventReminder.getBeforePeriodType() == null) {
      throw new AgendaException(AgendaExceptionType.REMINDER_DATE_CANT_COMPUTE);
    }
    if (event.isAllDay()) {
      ZoneId userTimeZone = event.getTimeZoneId();
      AgendaUserSettings userSettings = agendaUserSettingsService.getAgendaUserSettings(eventReminder.getReceiverId());
      if (userSettings != null && userSettings.getTimeZoneId() != null) {
        userTimeZone = ZoneId.of(userSettings.getTimeZoneId());
      } else if (userTimeZone == null) {
        userTimeZone = ZoneOffset.UTC;
      }
      eventStartDate = eventStartDate.toLocalDate().atStartOfDay(userTimeZone);
    }
    ZonedDateTime reminderDate = null;
    if (eventReminder.getBefore() > 0) {
      reminderDate = eventStartDate.minus(eventReminder.getBefore(), eventReminder.getBeforePeriodType().getTemporalUnit())
                                   .withZoneSameInstant(ZoneOffset.UTC);
    } else {
      reminderDate = eventStartDate;
    }
    return reminderDate;
  }

  /**
   * Hands one reminder to the notification executor. Package-private so that
   * a test can tell which reminders {@link #sendReminders()} lets through
   * without a running notification service.
   *
   * @param eventReminder the reminder
   */
  void sendReminderNotification(EventReminder eventReminder) {
    NotificationContext ctx = NotificationContextImpl.cloneInstance();
    ctx.append(EVENT_AGENDA_REMINDER, eventReminder);
    NotificationCommand command = ctx.makeCommand(PluginKey.key(AGENDA_REMINDER_NOTIFICATION_PLUGIN));
    ctx.getNotificationExecutor().with(command).execute(ctx);
  }

}
