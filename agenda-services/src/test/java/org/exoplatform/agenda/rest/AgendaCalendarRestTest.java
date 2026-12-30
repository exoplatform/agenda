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
package org.exoplatform.agenda.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import javax.ws.rs.core.HttpHeaders;
import javax.ws.rs.core.Response;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.exoplatform.agenda.model.Calendar;
import org.exoplatform.agenda.model.CalendarPermission;
import org.exoplatform.agenda.service.AgendaCalendarService;
import org.exoplatform.services.security.ConversationState;
import org.exoplatform.services.security.Identity;
import org.exoplatform.social.core.manager.IdentityManager;

/**
 * The calendar list answers with a tag of its content, and without a body to
 * the client which already holds that content.
 */
class AgendaCalendarRestTest {

  private AgendaCalendarService calendarService;

  private AgendaCalendarRest    rest;

  @BeforeEach
  void setUp() {
    calendarService = mock(AgendaCalendarService.class);
    rest = new AgendaCalendarRest(calendarService, mock(IdentityManager.class));
    signIn("alice");
  }

  @AfterEach
  void tearDown() {
    ConversationState.setCurrent(null);
  }

  @Test
  void theSameCalendarsAnswerTheSameTag() throws Exception {
    withCalendar("alice", "Personal", true);

    Response first = list(null);
    Response second = list(null);

    assertEquals(200, first.getStatus());
    assertTrue(body(first).contains("\"title\":\"Personal\""));
    assertTrue(eTag(first).matches("W/\"[0-9a-f]{64}\""));
    assertEquals(eTag(first), eTag(second));
    assertEquals("private, no-cache", cacheControl(first));
  }

  @Test
  void anotherNameRightOrReaderAnswersAnotherTag() throws Exception {
    withCalendar("alice", "Personal", true);
    withCalendar("bob", "Personal", false);
    String eTag = eTag(list(null));

    signIn("bob");
    Response otherReader = list(eTag);
    assertEquals(200, otherReader.getStatus());
    assertNotEquals(eTag, eTag(otherReader));

    signIn("alice");
    withCalendar("alice", "Personal", false);
    assertNotEquals(eTag, eTag(list(null)));
    withCalendar("alice", "Renamed", true);
    assertNotEquals(eTag, eTag(list(null)));
  }

  @Test
  void theClientHoldingTheContentIsAnsweredNotModified() throws Exception {
    withCalendar("alice", "Personal", true);
    String eTag = eTag(list(null));

    String hash = eTag.substring(3, eTag.length() - 1);

    // As sent, without the W/, as compressed by a proxy and in a list
    for (String ifNoneMatch : List.of(eTag,
                                      "\"" + hash + "\"",
                                      "W/\"" + hash + "-gzip\"",
                                      "\"other\", " + eTag)) {
      Response response = list(ifNoneMatch);

      assertEquals(304, response.getStatus(), ifNoneMatch);
      assertNull(response.getEntity());
      assertEquals(eTag, eTag(response));
      assertEquals("private, no-cache", cacheControl(response));
    }
  }

  @Test
  void theClientHoldingAnotherContentIsAnsweredTheBody() throws Exception {
    withCalendar("alice", "Personal", true);
    String eTag = eTag(list(null));
    withCalendar("alice", "Renamed", true);

    Response response = list(eTag);

    assertEquals(200, response.getStatus());
    assertTrue(body(response).contains("\"title\":\"Renamed\""));
    assertNotEquals(eTag, eTag(response));
  }

  private void signIn(String username) {
    ConversationState.setCurrent(new ConversationState(new Identity(username)));
  }

  private void withCalendar(String username, String title, boolean canEdit) throws Exception {
    Calendar calendar = new Calendar();
    calendar.setId(1);
    calendar.setOwnerId(2);
    calendar.setTitle(title);
    calendar.setAcl(new CalendarPermission(true, canEdit, false));
    when(calendarService.getCalendars(0, 10, username)).thenReturn(new ArrayList<>(List.of(calendar)));
  }

  private Response list(String ifNoneMatch) {
    return rest.list(null, false, 0, 10, ifNoneMatch);
  }

  private static String body(Response response) {
    return new String((byte[]) response.getEntity(), StandardCharsets.UTF_8);
  }

  private static String eTag(Response response) {
    return String.valueOf(response.getMetadata().getFirst(HttpHeaders.ETAG));
  }

  private static String cacheControl(Response response) {
    return String.valueOf(response.getMetadata().getFirst(HttpHeaders.CACHE_CONTROL));
  }

}
