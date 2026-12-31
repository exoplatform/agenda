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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.manager.IdentityManager;

import io.meeds.mcp.server.plugin.McpToolCallPrecheck;

/**
 * Gives back to the assistant, before the approval card, the times it wrote
 * with the offset of another season, and a repeated meeting for somebody whose
 * time zone isn't known. The user then sees one card only, with the right hour
 * (EXO-98648).
 */
@Service(AgendaMeetingZonePrecheck.BEAN_NAME)
@Profile("mcp-server")
public class AgendaMeetingZonePrecheck implements McpToolCallPrecheck {

  /** The bean's name, unique across the add-ons' prechecks. */
  public static final String        BEAN_NAME   = "agendaMeetingZonePrecheck";

  /** The tool that creates a meeting. */
  static final String               CREATE_TOOL = "create_agenda_event";

  /** The tool that changes a meeting. */
  static final String               UPDATE_TOOL = "update_agenda_event";

  /** The tool that proposes several dates. */
  static final String               POLL_TOOL   = "create_date_poll";

  private static final Set<String>  TOOLS       = Set.of(CREATE_TOOL, UPDATE_TOOL, POLL_TOOL);

  private final AgendaMeetingZone   meetingZone;

  private final AgendaEventService  agendaEventService;

  private final IdentityManager     identityManager;

  /**
   * @param meetingZone the rules on the zone and the offsets
   * @param agendaEventService reads the event the call names, and who may edit
   *          it
   * @param identityManager reads the user's identity
   */
  @Autowired
  public AgendaMeetingZonePrecheck(AgendaMeetingZone meetingZone,
                                   AgendaEventService agendaEventService,
                                   IdentityManager identityManager) {
    this.meetingZone = meetingZone;
    this.agendaEventService = agendaEventService;
    this.identityManager = identityManager;
  }

  /**
   * @param toolName the MCP tool name
   * @return true for the tools that write the times of a meeting
   */
  @Override
  public boolean supports(String toolName) {
    return toolName != null && TOOLS.contains(toolName);
  }

  /**
   * @param toolName the MCP tool name
   * @param arguments the call arguments
   * @param username the user the call runs as
   * @throws IllegalArgumentException when the assistant has to write the times
   *           again, or to ask the user's city first
   */
  @Override
  public void check(String toolName, Map<String, Object> arguments, String username) {
    boolean repeated = StringUtils.isNotBlank(toText(arguments.get("recurrenceFrequency")));
    if (UPDATE_TOOL.equals(toolName)) {
      Event event = findEditableEvent(NumberUtils.toLong(toText(arguments.get("eventId"))), username);
      if (event == null || event.isAllDay()) {
        return;
      }
      repeated = repeated && AgendaMeetingZone.isSingleInUtc(event);
    }
    if (repeated) {
      meetingZone.checkZoneForSeries(username);
    }
    meetingZone.checkOffsets(username, POLL_TOOL.equals(toolName) ? getSlotTimes(arguments) : getTimes(arguments));
  }

  /**
   * @param arguments the arguments of a creation or a change
   * @return its start and its end, null when not given
   */
  private List<String> getTimes(Map<String, Object> arguments) {
    return Arrays.asList(toText(arguments.get("start")), toText(arguments.get("end")));
  }

  /**
   * @param arguments the arguments of a date poll
   * @return the start and the end of each slot it proposes
   */
  private List<String> getSlotTimes(Map<String, Object> arguments) {
    List<String> times = new ArrayList<>();
    if (arguments.get("proposedSlots") instanceof List<?> slots) {
      slots.stream().filter(Objects::nonNull).forEach(slot -> times.addAll(List.of(slot.toString().split("\\|"))));
    }
    return times;
  }

  /**
   * @param eventId the event the call names
   * @param username the user the call runs as
   * @return the event, null when it can't be found or the user may not edit it:
   *         the call is then left to the tool's own refusal, and the text of a
   *         failed reading isn't for the model
   */
  private Event findEditableEvent(long eventId, String username) {
    try {
      Event event = eventId <= 0 ? null : agendaEventService.getEventById(eventId);
      Identity identity = event == null ? null : identityManager.getOrCreateUserIdentity(username);
      return identity != null && agendaEventService.canUpdateEvent(event, identity.getIdentityId()) ? event : null;
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /**
   * @param argument an argument of the call, or null
   * @return its text, or null
   */
  private String toText(Object argument) {
    return Objects.toString(argument, null);
  }

}
