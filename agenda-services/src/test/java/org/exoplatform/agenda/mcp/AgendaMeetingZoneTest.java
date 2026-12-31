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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import io.meeds.mcp.server.constant.Origin;
import io.meeds.mcp.server.model.ActingIdentity;
import io.meeds.mcp.server.util.McpToolUtils;
import io.meeds.social.timezone.service.UserTimeZoneService;

/** The zone the assistant stores with a meeting, and the offsets it is given back. */
class AgendaMeetingZoneTest {

  private static final String USER = "mary";

  private UserTimeZoneService userTimeZoneService;

  private AgendaMeetingZone   meetingZone;

  @BeforeEach
  void setUp() {
    userTimeZoneService = mock(UserTimeZoneService.class);
    meetingZone = new AgendaMeetingZone(userTimeZoneService);
  }

  @Test
  void theZoneStoredIsTheOneOfThePersonAsking() {
    in("Europe/Paris");
    assertEquals(ZoneId.of("Europe/Paris"), meetingZone.getZoneToStore(USER));
    assertDoesNotThrow(() -> meetingZone.checkZoneForSeries(USER));
  }

  @Test
  void aRepeatedMeetingWaitsForAKnownZone() {
    for (String unknown : new String[] { null, " ", "Nowhere/City" }) {
      in(unknown);
      assertEquals(ZoneOffset.UTC, meetingZone.getZoneToStore(USER));
      String text = seriesRefusal();
      assertTrue(text.contains("set_my_timezone") && text.contains("which city"), text);
    }
  }

  @Test
  void aZoneTheCalendarsCannotWriteIsNotAskedAgain() {
    // One the library answers nothing for, and one it answers empty
    for (String unwritten : new String[] { "+02:00", "America/Coyhaique" }) {
      in(unwritten);
      assertEquals(ZoneOffset.UTC, meetingZone.getZoneToStore(USER), unwritten);
      String text = seriesRefusal();
      assertTrue(text.contains("Don't ask for their city again"), text);
      assertFalse(text.contains("set_my_timezone"), text);
    }
  }

  @Test
  void aDigitalWorkerWritesInUtcAndIsNeverRefused() {
    in("Europe/Paris");
    as(ActingIdentity.agent("worker", "WORKER", Origin.SCHEDULE), () -> {
      assertEquals(ZoneOffset.UTC, meetingZone.getZoneToStore(USER));
      assertDoesNotThrow(() -> check("2027-04-12T10:00:00+01:00"));
      in(null);
      assertDoesNotThrow(() -> meetingZone.checkZoneForSeries(USER));
    });
  }

  @Test
  void anApprovedProposalTakesTheZoneOfWhoApprovedItAndIsNeverRefused() {
    in("Europe/Paris");
    as(ActingIdentity.person(USER, Origin.PROPOSAL), () -> {
      assertEquals(ZoneId.of("Europe/Paris"), meetingZone.getZoneToStore(USER));
      assertDoesNotThrow(() -> check("2027-04-12T10:00:00+01:00"));
      in(null);
      assertDoesNotThrow(() -> meetingZone.checkZoneForSeries(USER));
    });
  }

  @Test
  void aPersonsScheduledRunIsRefusedLikeAChat() {
    in(null);
    as(ActingIdentity.person(USER, Origin.SCHEDULE), () -> assertThrows(IllegalArgumentException.class,
                                                                       () -> meetingZone.checkZoneForSeries(USER)));
  }

  @Test
  void anIdentityThatCannotBeReadIsAPersons() {
    in(null);
    try (MockedStatic<McpToolUtils> utils = mockStatic(McpToolUtils.class)) {
      utils.when(McpToolUtils::getCurrentActingIdentity).thenThrow(new IllegalStateException("refused"));
      assertThrows(IllegalArgumentException.class, () -> meetingZone.checkZoneForSeries(USER));
    }
  }

  @Test
  void theOffsetOfAnotherSeasonIsGivenBackWithBothReadings() {
    assertGivenBack("Europe/Paris", "2027-04-12T10:00:00+01:00", "2027-04-12T10:00:00+02:00", "2027-04-12T11:00:00+02:00");
    assertGivenBack("Europe/Paris", "2027-12-06T10:00:00+02:00", "2027-12-06T10:00:00+01:00", "2027-12-06T09:00:00+01:00");
    assertGivenBack("Europe/London", "2027-07-05T10:00:00Z", "2027-07-05T10:00:00+01:00", "2027-07-05T11:00:00+01:00");
    assertGivenBack("America/New_York", "2027-03-22T10:00:00-05:00", "2027-03-22T10:00:00-04:00", "2027-03-22T11:00:00-04:00");
    assertGivenBack("Australia/Sydney", "2027-07-05T10:00:00+11:00", "2027-07-05T10:00:00+10:00", "2027-07-05T09:00:00+10:00");
  }

  @Test
  void theRightOffsetAndTheOneOfAnotherCityAreAccepted() {
    assertAccepted("Europe/Paris", "2027-01-11T10:00:00+01:00", "2027-04-12T10:00:00+02:00");
    assertAccepted("Europe/London", "2027-01-11T10:00:00Z", "2027-01-11T10:00:00+00:00");
    assertAccepted("Africa/Tunis", "2027-01-11T10:00:00+01:00", "2027-07-05T10:00:00+01:00");
    assertAccepted("Europe/Paris", "2027-04-12T10:00:00-04:00", "2027-04-12T08:00:00Z");
  }

  @Test
  void theHourTheClocksSkipOrRepeatHasOneAnswer() {
    in("Europe/Paris");
    String skipped = offsetsRefusal("2027-03-28T02:30:00+01:00");
    assertTrue(skipped.contains("write 2027-03-28T03:30:00+02:00"), skipped);
    assertFalse(skipped.contains("local hour"), skipped);
    assertAccepted("Europe/Paris", "2027-10-31T02:30:00+02:00", "2027-10-31T02:30:00+01:00");
  }

  @Test
  void aTimeWithoutAnOffsetIsGivenBack() {
    in("Europe/Paris");
    String text = offsetsRefusal("2027-04-12T10:00:00");
    assertTrue(text.contains("has no offset, write 2027-04-12T10:00:00+02:00"), text);
  }

  @Test
  void everyWrongTimeIsNamedAtOnceAndTheOthersAreNot() {
    in("Europe/Paris");
    String text = offsetsRefusal("2027-04-12T10:00:00+01:00", null, "tomorrow", "2027-04-13T10:00:00+02:00", "2027-04-12T11:00:00+01:00");
    assertTrue(text.contains("'2027-04-12T10:00:00+01:00'") && text.contains("'2027-04-12T11:00:00+01:00'"), text);
    assertFalse(text.contains("2027-04-13") || text.contains("tomorrow") || text.contains("null"), text);
  }

  @Test
  void withoutAZoneNoTimeIsGivenBack() {
    assertAccepted(null, "2027-04-12T10:00:00+01:00", "2027-04-12T10:00:00");
  }

  /** What the message proposes is accepted next, or the assistant would loop. */
  private void assertGivenBack(String zone, String written, String sameHour, String sameMoment) {
    in(zone);
    String text = offsetsRefusal(written);
    assertTrue(text.contains("write " + sameHour + " if 10:00 is the user's local hour, or " + sameMoment), text);
    assertAccepted(zone, sameHour, sameMoment);
  }

  private void assertAccepted(String zone, String... times) {
    in(zone);
    assertDoesNotThrow(() -> check(times));
  }

  private String offsetsRefusal(String... times) {
    return assertThrows(IllegalArgumentException.class, () -> check(times)).getMessage();
  }

  private String seriesRefusal() {
    return assertThrows(IllegalArgumentException.class, () -> meetingZone.checkZoneForSeries(USER)).getMessage();
  }

  private void check(String... times) {
    meetingZone.checkOffsets(USER, Arrays.asList(times));
  }

  private void in(String zone) {
    when(userTimeZoneService.getUserTimeZone(USER)).thenReturn(zone);
  }

  private void as(ActingIdentity identity, Runnable call) {
    try (MockedStatic<McpToolUtils> utils = mockStatic(McpToolUtils.class)) {
      utils.when(McpToolUtils::getCurrentActingIdentity).thenReturn(identity);
      call.run();
    }
  }

}
