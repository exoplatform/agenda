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
package org.exoplatform.agenda.util;

import java.text.ParseException;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import net.fortuna.ical4j.model.Recur;

import org.exoplatform.agenda.exception.AgendaException;
import org.exoplatform.agenda.exception.AgendaExceptionType;
import org.exoplatform.agenda.exception.UncomputableRecurrenceException;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventRecurrence;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;

/**
 * Tells whether a recurrence can be saved, and reports the stored series a
 * read leaves out because their dates can't be computed.
 */
public final class RecurrenceRules {

  private static final Log       LOG             = ExoLogger.getLogger(RecurrenceRules.class);

  /** The series already reported as left out of a read: each is reported once */
  private static final Set<Long> REPORTED_SERIES = ConcurrentHashMap.newKeySet();

  private RecurrenceRules() {
  }

  /**
   * Refuses the recurrence of an event about to be saved: a missing frequency
   * or interval, a value out of its range, a week number in a rule that isn't
   * yearly, or dates the calendar library can't compute.
   *
   * @param event the event, with its start, end, time zone and recurrence
   * @throws AgendaException when the recurrence is refused
   */
  public static void check(Event event) throws AgendaException {
    EventRecurrence recurrence = event.getRecurrence();
    checkMandatory(recurrence);
    checkComputable(event);
  }

  /**
   * Refuses a recurrence without a frequency or an interval.
   *
   * @param recurrence the recurrence, or null
   * @throws AgendaException when one of them is missing
   */
  public static void checkMandatory(EventRecurrence recurrence) throws AgendaException {
    if (recurrence == null) {
      return;
    }
    if (recurrence.getFrequency() == null) {
      throw new AgendaException(AgendaExceptionType.EVENT_RECURRENCE_FREQUENCY_MANDATORY);
    }
    if (recurrence.getInterval() <= 0) {
      throw new AgendaException(AgendaExceptionType.EVENT_RECURRENCE_INTERVAL_MANDATORY);
    }
  }

  /**
   * The same refusal for a save that moves the dates of a series whose stored
   * recurrence it doesn't rewrite.
   *
   * @param event the series, with its new dates
   * @throws AgendaException when its dates can't be computed
   */
  public static void checkComputable(Event event) throws AgendaException {
    EventRecurrence recurrence = event.getRecurrence();
    if (recurrence == null) {
      return;
    }
    if (recurrence.getByDay() != null && recurrence.getByDay().stream().anyMatch(Objects::isNull)) {
      throw notComputable(null);
    }
    try {
      ZoneId zoneId = event.getTimeZoneId() == null ? ZoneId.of("UTC") : event.getTimeZoneId();
      Recur recur = Utils.getICalendarRecur(recurrence, zoneId);
      // The values are checked by the parser, not by the builder
      Recur parsed = new Recur(recur.toString());
      if (parsed.getFrequency() != Recur.Frequency.YEARLY && !parsed.getWeekNoList().isEmpty()) {
        throw notComputable(null);
      }
      ZonedDateTime start = event.getStart();
      ZonedDateTime end = event.getEnd();
      if (event.isAllDay()) {
        start = start.toLocalDate().atStartOfDay(zoneId);
        end = end.toLocalDate().atStartOfDay(zoneId).plusDays(1).minusSeconds(1);
      } else {
        start = start.withZoneSameInstant(zoneId);
        end = end.withZoneSameInstant(zoneId);
      }
      EntityMapper.writtenDates(recurrence,
                                recur,
                                event.getSummary(),
                                event.isAllDay(),
                                start,
                                end,
                                zoneId,
                                Utils.getICalTimeZone(zoneId));
    } catch (ParseException | IllegalArgumentException | IndexOutOfBoundsException | ArithmeticException | DateTimeException e) {
      throw notComputable(e);
    }
  }

  private static AgendaException notComputable(Exception cause) {
    return new AgendaException(AgendaExceptionType.EVENT_RECURRENCE_NOT_COMPUTABLE, cause);
  }

  /**
   * Logs, once for each series, that a read left it out.
   *
   * @param e what the read failed on
   */
  public static void reportLeftOut(UncomputableRecurrenceException e) {
    if (REPORTED_SERIES.add(e.getEventId())) {
      LOG.warn("The series " + e.getEventId() + " is left out of the calendar: its recurrence can't be computed", e);
    }
  }

  /**
   * @param failure a failure, or null
   * @return the unreadable recurrence among it and its causes, or null
   */
  public static UncomputableRecurrenceException findUncomputable(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof UncomputableRecurrenceException uncomputable) {
        return uncomputable;
      }
    }
    return null;
  }
}
