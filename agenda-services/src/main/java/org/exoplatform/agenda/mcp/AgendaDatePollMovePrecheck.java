/**
 * Copyright (C) 2026 eXo Platform SAS.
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

import java.time.DateTimeException;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.apache.commons.lang3.math.NumberUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventRecurrence;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.commons.exception.ObjectNotFoundException;
import org.exoplatform.social.core.manager.IdentityManager;

import io.meeds.mcp.server.plugin.McpToolCallPrecheck;

/**
 * Refuses to move a date poll before the approval card, and to change a series
 * that would lose dates changed or answered on their own unless the call says
 * the user accepts it, so that nobody approves a change the tool would then
 * refuse. A call this check can't read,
 * or an event the user can't, is left to the tool's own refusal.
 */
@Service(AgendaDatePollMovePrecheck.BEAN_NAME)
@Profile("mcp-server")
public class AgendaDatePollMovePrecheck implements McpToolCallPrecheck {

  /** The bean's name, unique across the add-ons' prechecks. */
  public static final String       BEAN_NAME = "agendaDatePollMovePrecheck";

  /** The tool that changes an event's start and end. */
  static final String              TOOL      = "update_agenda_event";

  /** The argument that says the user accepts to lose dates of a series. */
  static final String              ACCEPT_LOST_DATES = "acceptLostDates";

  private final AgendaEventService agendaEventService;

  private final IdentityManager    identityManager;

  /**
   * @param agendaEventService reads the event the call names
   * @param identityManager reads the user's identity
   */
  @Autowired
  public AgendaDatePollMovePrecheck(AgendaEventService agendaEventService, IdentityManager identityManager) {
    this.agendaEventService = agendaEventService;
    this.identityManager = identityManager;
  }

  /**
   * @param toolName the MCP tool name
   * @return true for the tool that changes an event's start and end
   */
  @Override
  public boolean supports(String toolName) {
    return TOOL.equals(toolName);
  }

  /**
   * @param toolName the MCP tool name
   * @param arguments the call arguments
   * @param username the user the call runs as
   * @throws IllegalArgumentException when the event is a date poll and its
   *           start or its end would change, or when dates of a series would be
   *           lost and the call doesn't say the user accepts it
   */
  @Override
  public void check(String toolName, Map<String, Object> arguments, String username) {
    String start = toText(arguments.get("start"));
    String end = toText(arguments.get("end"));
    long eventId = NumberUtils.toLong(toText(arguments.get("eventId")));
    if (eventId <= 0 || (start == null && end == null && arguments.get("recurrenceFrequency") == null)) {
      return;
    }
    Event event = findEvent(eventId, username);
    if (event == null) {
      return;
    }
    try {
      AgendaEventMcpTool.checkDatePollNotMoved(event, start, end);
    } catch (DateTimeException e) {
      // The tool refuses the date itself, with its own message
      return;
    }
    if (!Boolean.parseBoolean(toText(arguments.get(ACCEPT_LOST_DATES)))) {
      AgendaEventMcpTool.checkNoDateLost(eventId, findLostDates(event, start, end, arguments, username));
    }
  }

  /**
   * @param event the event the call names
   * @param start its new start, or null
   * @param end its new end, or null
   * @param arguments the call arguments
   * @param username the user the call runs as
   * @return the dates the change would lose, empty when they can't be read: the
   *         tool then refuses the call itself
   */
  private List<String> findLostDates(Event event, String start, String end, Map<String, Object> arguments, String username) {
    try {
      EventRecurrence recurrence =
                                 AgendaEventMcpTool.buildRecurrence(event,
                                                                    start,
                                                                    toText(arguments.get("recurrenceFrequency")),
                                                                    NumberUtils.toInt(toText(arguments.get("recurrenceInterval"))),
                                                                    toText(arguments.get("recurrenceUntil")),
                                                                    NumberUtils.toInt(toText(arguments.get("recurrenceCount"))));
      long userIdentityId = identityManager.getOrCreateUserIdentity(username).getIdentityId();
      return AgendaEventMcpTool.findLostDates(agendaEventService, event, start, end, recurrence, userIdentityId);
    } catch (IllegalAccessException | ObjectNotFoundException | IllegalArgumentException | DateTimeException
        | StringIndexOutOfBoundsException e) {
      return List.of();
    }
  }

  /**
   * @param eventId the event the call names
   * @param username the user the call runs as
   * @return the event, null when the user can't read it or it can't be found:
   *         the text of such a failure isn't for the model, which reads the
   *         message of an {@link IllegalArgumentException} as it is
   */
  private Event findEvent(long eventId, String username) {
    try {
      long userIdentityId = identityManager.getOrCreateUserIdentity(username).getIdentityId();
      return agendaEventService.getEventById(eventId, ZoneOffset.UTC, userIdentityId);
    } catch (IllegalAccessException | IllegalArgumentException e) {
      return null;
    }
  }

  /**
   * @param argument an argument of the call, or null
   * @return its text, or null
   */
  private String toText(Object argument) {
    return argument == null ? null : argument.toString();
  }

}
