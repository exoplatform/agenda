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

import java.util.Map;
import java.util.Objects;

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
 * Refuses before the approval card what the cancellation tools would refuse
 * after it: a cancellation that names no date, and any by a user who may not
 * edit the event. Nobody then approves « Cancel » for nothing, and the
 * assistant can say that they can only decline. A complete call on an
 * event the user can't read is left to the tool's own refusal.
 */
@Service(AgendaCancelPrecheck.BEAN_NAME)
@Profile("mcp-server")
public class AgendaCancelPrecheck implements McpToolCallPrecheck {

  /** The bean's name, unique across the add-ons' prechecks. */
  public static final String       BEAN_NAME   = "agendaCancelPrecheck";

  /** The tool that cancels one date of a series. */
  static final String              CANCEL_TOOL = "cancel_agenda_event";

  /** The tool that cancels a whole meeting or series. */
  static final String              DELETE_TOOL = "delete_agenda_event";

  private final AgendaEventService agendaEventService;

  private final IdentityManager    identityManager;

  /**
   * @param agendaEventService reads the event the call names, and who may edit
   *          it
   * @param identityManager reads the user's identity
   */
  @Autowired
  public AgendaCancelPrecheck(AgendaEventService agendaEventService, IdentityManager identityManager) {
    this.agendaEventService = agendaEventService;
    this.identityManager = identityManager;
  }

  /**
   * @param toolName the MCP tool name
   * @return true for the two tools that cancel an event for everybody
   */
  @Override
  public boolean supports(String toolName) {
    return CANCEL_TOOL.equals(toolName) || DELETE_TOOL.equals(toolName);
  }

  /**
   * @param toolName the MCP tool name
   * @param arguments the call arguments
   * @param username the user the call runs as
   * @throws IllegalArgumentException when the call cancels nothing, or when the
   *           user may not edit the event
   */
  @Override
  public void check(String toolName, Map<String, Object> arguments, String username) {
    boolean complete = DELETE_TOOL.equals(toolName)
        || StringUtils.isNotBlank(Objects.toString(arguments.get("occurrenceId"), null));
    long eventId = NumberUtils.toLong(Objects.toString(arguments.get("eventId"), null));
    AgendaEventMcpTool.checkCancellation(!isRefusedToEdit(eventId, username), complete);
  }

  /**
   * @param eventId the event the call names
   * @param username the user the call runs as
   * @return true when the user can read the event but not edit it; false for an
   *         event they can't read or that can't be found: a complete call is
   *         then left to the tool's own refusal, and the text of a failed
   *         reading isn't for the model
   */
  private boolean isRefusedToEdit(long eventId, String username) {
    try {
      Event event = eventId <= 0 ? null : agendaEventService.getEventById(eventId);
      Identity identity = event == null ? null : identityManager.getOrCreateUserIdentity(username);
      return identity != null
          && agendaEventService.canAccessEvent(event, identity.getIdentityId())
          && !agendaEventService.canUpdateEvent(event, identity.getIdentityId());
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

}
