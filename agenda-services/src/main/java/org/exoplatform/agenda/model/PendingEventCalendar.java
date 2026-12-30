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
package org.exoplatform.agenda.model;

/**
 * A calendar holding pending events of a user, with what tells whether they
 * count.
 *
 * @param calendarId identifier of the calendar
 * @param ownerId identity identifier of the calendar's owner
 * @param subscription whether a subscribed feed fills the calendar
 * @param eventCount number of the user's pending events in the calendar
 * @param userInvited whether the user is invited by name to one of these events
 */
public record PendingEventCalendar(long calendarId, long ownerId, boolean subscription, long eventCount, boolean userInvited) {
}
