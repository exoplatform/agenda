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
package org.exoplatform.agenda.plugin;

import java.util.Collections;
import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.stereotype.Service;

import org.exoplatform.agenda.model.Calendar;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventConference;
import org.exoplatform.agenda.service.AgendaCalendarService;
import org.exoplatform.agenda.service.AgendaEventConferenceService;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;
import org.exoplatform.webconferencing.EventCalendarRights;

/**
 * Tells the web conferencing add-on whether a user may create the events of a
 * user's calendars, whether a user may edit an event, and what links the web
 * conferences of an event hold (EXO-91690): the call of an event follows
 * these answers.
 * <p>
 * The bean is not created at all on a server without web conferencing
 * ({@code @ConditionalOnClass}, read from the class metadata, never loading
 * the class), and web conferencing, which finds its {@link EventCalendarRights}
 * in the container at each use, then leaves the call of an event to its host.
 * It carries {@code @Service} with a name of its own, because the Kernel bridge
 * exports only such beans to the other contexts and skips one whose name a
 * context holds, and it is not final so that the export can proxy it. <b>The
 * only class of agenda that names a type of web conferencing's</b>. It carries
 * no rule of its own: {@link AgendaCalendarService} and
 * {@link AgendaEventService} decide.
 */
@Service("agendaEventCalendarRights")
@ConditionalOnClass(EventCalendarRights.class)
public class AgendaEventCalendarRights implements EventCalendarRights {

  private static final Log                     LOG = ExoLogger.getLogger(AgendaEventCalendarRights.class);

  private final AgendaCalendarService          calendarService;

  private final AgendaEventService             eventService;

  private final AgendaEventConferenceService   conferenceService;

  public AgendaEventCalendarRights(AgendaCalendarService calendarService,
                                   AgendaEventService eventService,
                                   AgendaEventConferenceService conferenceService) {
    this.calendarService = calendarService;
    this.eventService = eventService;
    this.conferenceService = conferenceService;
  }

  /**
   * {@inheritDoc} A subscribed calendar takes no event, and a deleted one is
   * not asked. A failure of the agenda is read as no right.
   */
  @Override
  public boolean canCreateEventIn(long ownerIdentityId, long userIdentityId) {
    try {
      for (Long calendarId : calendarService.getCalendarIdsByOwnerId(ownerIdentityId)) {
        Calendar calendar = calendarService.getCalendarById(calendarId);
        if (calendar != null && !calendar.isDeleted() && eventService.canCreateEvent(calendar, userIdentityId)) {
          return true;
        }
      }
      return false;
    } catch (RuntimeException e) {
      LOG.warn("Could not read whether identity {} may create events in the calendars of identity {}, read as not",
               userIdentityId,
               ownerIdentityId,
               e);
      return false;
    }
  }

  /**
   * {@inheritDoc} The event is read without the user's time zone; an event of
   * a deleted calendar, or of a calendar of another owner, gives no right. A
   * failure of the agenda is read as no right.
   */
  @Override
  public boolean canUpdateEvent(long eventId, long ownerIdentityId, long userIdentityId) {
    try {
      Event event = eventService.getEventById(eventId);
      if (event == null) {
        return false;
      }
      Calendar calendar = calendarService.getCalendarById(event.getCalendarId());
      return calendar != null && !calendar.isDeleted() && calendar.getOwnerId() == ownerIdentityId
          && eventService.canUpdateEvent(event, userIdentityId);
    } catch (RuntimeException e) {
      LOG.warn("Cannot tell whether user identity {} may edit event {}", userIdentityId, eventId, e);
      return false;
    }
  }

  /**
   * {@inheritDoc} A failure of the agenda is read as no link.
   */
  @Override
  public List<String> eventConferenceUrls(long eventId) {
    try {
      List<EventConference> conferences = conferenceService.getEventConferences(eventId);
      return conferences == null ? Collections.emptyList()
                                 : conferences.stream().map(EventConference::getUrl).filter(url -> url != null).toList();
    } catch (RuntimeException e) {
      LOG.warn("Cannot read the web conferences of event {}", eventId, e);
      return Collections.emptyList();
    }
  }
}
