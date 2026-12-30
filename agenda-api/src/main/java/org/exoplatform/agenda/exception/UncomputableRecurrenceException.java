/*
 * Copyright (C) 2026 eXo Platform SAS.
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
package org.exoplatform.agenda.exception;

/**
 * A stored recurrence that can't be read, or whose dates can't be computed. A
 * read over several series leaves such a series out.
 */
public class UncomputableRecurrenceException extends IllegalStateException {

  private static final long serialVersionUID = -2614905546183204017L;

  private final long        eventId;

  public UncomputableRecurrenceException(long eventId, Throwable cause) {
    super("The recurrence of event " + eventId + " can't be computed", cause);
    this.eventId = eventId;
  }

  /**
   * @return the identifier of the series
   */
  public long getEventId() {
    return eventId;
  }
}
