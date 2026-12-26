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
package org.exoplatform.agenda.listener;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import org.exoplatform.agenda.constant.AgendaEventModificationType;
import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.model.AgendaEventModification;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventAttendeeList;
import org.exoplatform.agenda.service.AgendaEventClashAlertService;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.services.listener.Asynchronous;
import org.exoplatform.services.listener.Event;
import org.exoplatform.services.listener.Listener;
import org.exoplatform.services.listener.ListenerService;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;

import io.meeds.common.ContainerTransactional;

import jakarta.annotation.PostConstruct;

/**
 * Hands EVA's alerts (EXO-97365) the clashes a meeting's change makes, and
 * retires the ones it resolves. Glue only: on a meeting's new dates or
 * status, an attendee's answer or a meeting's delete, it calls
 * {@link AgendaEventClashAlertService}, asynchronously, so the change never
 * waits, and never fails it.
 */
@Component
@Asynchronous
public class AgendaEventClashAlertListener extends Listener<Object, Object> {

  private static final Log             LOG = ExoLogger.getLogger(AgendaEventClashAlertListener.class);

  @Autowired
  private AgendaEventClashAlertService clashAlertService;

  @Autowired
  private ListenerService              listenerService;

  /**
   * Listens to the changes, answers and deletes of meetings.
   */
  @PostConstruct
  public void init() {
    listenerService.addListener(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, this);
    listenerService.addListener(Utils.POST_EVENT_RESPONSE_SAVED, this);
    listenerService.addListener(Utils.POST_DELETE_AGENDA_EVENT_EVENT, this);
  }

  /**
   * @param event a change of a meeting, whose source is what changed; an
   *          answer, whose data is the attendee's row; or a delete, whose
   *          data is the attendees read before it
   */
  @Override
  @ContainerTransactional
  public void onEvent(Event<Object, Object> event) {
    try {
      if (Utils.POST_EVENT_RESPONSE_SAVED.equals(event.getEventName())) {
        // NEEDS_ACTION is no answer an attendee gives: it is the start over of
        // a move, whose clashes the update itself hands over
        if (event.getData() instanceof EventAttendee attendee
            && attendee.getResponse() != EventAttendeeResponse.NEEDS_ACTION
            && (!(event.getSource() instanceof EventAttendee old) || old.getResponse() != attendee.getResponse())) {
          clashAlertService.attendeeAnswered(attendee.getEventId(), attendee.getIdentityId());
        }
      } else if (event.getSource() instanceof AgendaEventModification modification) {
        if (Utils.POST_DELETE_AGENDA_EVENT_EVENT.equals(event.getEventName())) {
          clashAlertService.eventDeleted(modification.getEventId(),
                                         modification.getFormerEvent(),
                                         event.getData() instanceof EventAttendeeList attendees ? attendees : null);
        } else if (modification.hasModifiedDate() || modification.hasModification(AgendaEventModificationType.STATUS_UPDATED)) {
          boolean moved = modification.hasModifiedDate();
          clashAlertService.eventChanged(modification.getEventId(),
                                         modification.getModifierId(),
                                         moved ? modification.getFormerStart() : null,
                                         moved ? modification.getFormerEnd() : null,
                                         moved ? modification.getFormerAcceptedIdentityIds() : null);
        }
      }
    } catch (RuntimeException e) {
      LOG.warn("A meeting's clashes couldn't be handed to EVA's alerts on {}", event.getEventName(), e);
    }
  }

}
