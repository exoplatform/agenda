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
package org.exoplatform.agenda.service;

import java.time.ZonedDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.util.Utils;

/**
 * The date a search shows a series at, with the rows it is looked for in: the
 * one an answer to the whole series is read at ({@link SeriesDates#readDate()}),
 * or a later one when the reader may not see it.
 */
final class NextDate {

  private final Event         series;

  private final List<Event>   rows;

  private final ZonedDateTime now;

  private ZonedDateTime       occurrenceId;

  private Event               row;

  private int                 refused;

  /**
   * @param series the series, as stored
   * @param rows the rows of its dates, cancelled ones included; those passed
   *          over are changed
   * @param now the current instant
   */
  NextDate(Event series, List<Event> rows, ZonedDateTime now) {
    this.series = series;
    this.rows = rows;
    this.now = now;
    find();
  }

  /**
   * @return the series, as stored
   */
  Event getSeries() {
    return series;
  }

  /**
   * @return the date's occurrence id, null when the series has no date
   */
  ZonedDateTime getOccurrenceId() {
    return occurrenceId;
  }

  /**
   * @return the date's row, the first created when it has several, null when
   *         it has none
   */
  Event getRow() {
    return row;
  }

  /**
   * @return how many dates were passed over
   */
  int getRefused() {
    return refused;
  }

  /**
   * Goes to the date after this one, which has a row: it is passed over as a
   * cancelled one.
   */
  void passOver() {
    row.setStatus(EventStatus.CANCELLED);
    refused++;
    find();
  }

  /**
   * @return the events whose attendees tell who may see the date, and what they
   *         may do with it
   */
  Stream<Long> readIds() {
    return row == null ? Stream.of(series.getId()) : Stream.of(series.getId(), row.getId());
  }

  /**
   * Finds the next date and its row.
   */
  private void find() {
    occurrenceId = new SeriesDates(series, () -> rows, now).readDate();
    row = occurrenceId == null ? null
                               : rows.stream()
                                     .filter(dateRow -> Utils.isSameSeriesDate(series,
                                                                               occurrenceId,
                                                                               dateRow.getOccurrence().getId()))
                                     .min(Comparator.comparing(Event::getId))
                                     .orElse(null);
  }

}
