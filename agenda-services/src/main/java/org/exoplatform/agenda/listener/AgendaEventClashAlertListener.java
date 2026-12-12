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

import org.exoplatform.agenda.model.AgendaEventModification;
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
 * Hands EVA's alerts (EXO-97365) the clashes a meeting's new dates make.
 * Glue only: on a change of a meeting's dates, it calls
 * {@link AgendaEventClashAlertService}, asynchronously, so the move never
 * waits, and never fails it.
 */
@Component
@Asynchronous
public class AgendaEventClashAlertListener extends Listener<AgendaEventModification, Object> {

  private static final Log             LOG = ExoLogger.getLogger(AgendaEventClashAlertListener.class);

  @Autowired
  private AgendaEventClashAlertService clashAlertService;

  @Autowired
  private ListenerService              listenerService;

  /**
   * Listens to the changes of meetings.
   */
  @PostConstruct
  public void init() {
    listenerService.addListener(Utils.POST_UPDATE_AGENDA_EVENT_EVENT, this);
  }

  /**
   * @param event a change of a meeting, whose source is what changed
   */
  @Override
  @ContainerTransactional
  public void onEvent(Event<AgendaEventModification, Object> event) {
    AgendaEventModification modification = event.getSource();
    if (modification == null || !modification.hasModifiedDate()) {
      return;
    }
    try {
      clashAlertService.eventDatesChanged(modification.getEventId(), modification.getModifierId());
    } catch (RuntimeException e) {
      LOG.warn("The clashes of the meeting {} couldn't be handed to EVA's alerts", modification.getEventId(), e);
    }
  }

}
