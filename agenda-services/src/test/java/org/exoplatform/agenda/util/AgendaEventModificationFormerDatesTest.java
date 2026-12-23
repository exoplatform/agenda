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
package org.exoplatform.agenda.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;

import org.exoplatform.agenda.model.AgendaEventModification;
import org.exoplatform.agenda.model.Event;

/**
 * A change of an event carries the dates the event had before it, which EVA's
 * alerts read to tell a clash a move made from one that already existed, and
 * never sends them in the change's web-socket message.
 */
class AgendaEventModificationFormerDatesTest {

  private static final ZoneId PARIS = ZoneId.of("Europe/Paris");

  /**
   * A move records the stored event's dates as the former ones. Mutant: the
   * former dates not set.
   */
  @Test
  void aMoveRecordsTheFormerDates() {
    ZonedDateTime start = ZonedDateTime.of(2027, 3, 9, 10, 0, 0, 0, PARIS);
    Event stored = event(start);
    Event moved = event(start.plusHours(2));
    AgendaEventModification modification = new AgendaEventModification(1L, 2L, 3L);

    Utils.detectEventModifiedFields(moved, stored, modification);

    assertTrue(modification.hasModifiedDate());
    assertEquals(start, modification.getFormerStart());
    assertEquals(start.plusHours(1), modification.getFormerEnd());
  }

  /**
   * The former dates stay out of the change's serialized forms: the
   * web-socket message's generator skips transient fields. Mutant: a field
   * no longer transient.
   *
   * @throws Exception never: the fields exist
   */
  @Test
  void theFormerDatesAreTransient() throws Exception {
    assertTrue(Modifier.isTransient(AgendaEventModification.class.getDeclaredField("formerStart").getModifiers()));
    assertTrue(Modifier.isTransient(AgendaEventModification.class.getDeclaredField("formerEnd").getModifiers()));
  }

  /**
   * The deleted event stays out of the web-socket message and of the change's
   * text form (EXO-98132). Mutants: a field no longer transient; the text
   * exclusion dropped.
   *
   * @throws Exception never: the field exists
   */
  @Test
  void theDeletedEventIsNeitherSentNorPrinted() throws Exception {
    assertTrue(Modifier.isTransient(AgendaEventModification.class.getDeclaredField("formerEvent").getModifiers()));
    Event deleted = event(ZonedDateTime.of(2027, 3, 9, 10, 0, 0, 0, PARIS));
    deleted.setSummary("Budget review");
    AgendaEventModification modification = new AgendaEventModification(1L, 2L, 3L);
    modification.setFormerEvent(deleted);

    assertFalse(modification.toString().contains("Budget review"));
  }

  /**
   * @param start its start
   * @return an hour-long event in Paris
   */
  private static Event event(ZonedDateTime start) {
    Event event = new Event();
    event.setStart(start);
    event.setEnd(start.plusHours(1));
    event.setTimeZoneId(PARIS);
    return event;
  }

}
