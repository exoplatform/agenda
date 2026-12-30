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

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import io.meeds.mcp.server.model.McpToolGrantConstraint;
import io.meeds.mcp.server.plugin.McpToolGrantConstraintEvaluator;

/**
 * Keeps on its approval card every change of an event that accepts to lose
 * dates of a series: a standing approval of the tool never covers it.
 */
@Service("agendaLostDatesGrantConstraintEvaluator")
@Profile("mcp-server")
public class AgendaLostDatesGrantConstraintEvaluator implements McpToolGrantConstraintEvaluator {

  /**
   * @param toolName an MCP tool name
   * @return true for the tool that changes an event
   */
  @Override
  public boolean supports(String toolName) {
    return AgendaDatePollMovePrecheck.TOOL.equals(toolName);
  }

  /**
   * @param toolName an MCP tool name
   * @param arguments the call's arguments
   * @return true only when the call doesn't accept to lose dates
   */
  @Override
  public boolean allowsStandingApproval(String toolName, Map<String, Object> arguments) {
    Object accepted = arguments.get(AgendaDatePollMovePrecheck.ACCEPT_LOST_DATES);
    return accepted == null || "false".equalsIgnoreCase(accepted.toString());
  }

  /**
   * @param toolName an MCP tool name
   * @param arguments the call's arguments
   * @return null: the card offers no limit on the arguments
   */
  @Override
  public McpToolGrantConstraint proposeConstraint(String toolName, Map<String, Object> arguments) {
    return null;
  }

  /**
   * @param toolName an MCP tool name
   * @param arguments the call's arguments
   * @param constraint a stored approval's limit
   * @return false: no limit is ever offered for this tool
   */
  @Override
  public boolean matches(String toolName, Map<String, Object> arguments, McpToolGrantConstraint constraint) {
    return false;
  }

}
