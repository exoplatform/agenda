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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.exoplatform.agenda.model.Calendar;
import org.exoplatform.agenda.model.PendingEventCalendar;
import org.exoplatform.agenda.search.AgendaSearchConnector;
import org.exoplatform.agenda.storage.AgendaCalendarStorage;
import org.exoplatform.agenda.storage.AgendaEventStorage;
import org.exoplatform.commons.utils.ListAccess;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.container.xml.ValuesParam;
import org.exoplatform.services.listener.ListenerService;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.identity.provider.OrganizationIdentityProvider;
import org.exoplatform.social.core.identity.provider.SpaceIdentityProvider;
import org.exoplatform.social.core.manager.IdentityManager;
import org.exoplatform.social.core.space.model.Space;
import org.exoplatform.social.core.space.spi.SpaceService;
import org.exoplatform.social.metadata.MetadataService;

/**
 * Which calendars count among those of a user's pending events, when no owner
 * is named, and what the two reads ask of the storage.
 */
class AgendaEventPendingCalendarsTest {

  private static final long       USER                = 7;

  private static final long       SPACE               = 11;

  private static final long       STRANGER            = 1;

  private static final long       GONE_OWNER          = 99;

  private static final long       SPACE_CALENDAR      = 21;

  private static final long       GONE_CALENDAR       = 22;

  private static final long       INVITED_CALENDAR    = 23;

  private static final long       ATTENDED_CALENDAR   = 24;

  private static final long       OTHER_CALENDAR      = 25;

  private static final long       SUBSCRIBED_CALENDAR = 26;

  private static final long       USER_CALENDAR       = 27;

  private static final List<Long> ATTENDEE_IDS        = List.of(USER, SPACE);

  private AgendaEventStorage      eventStorage;

  private AgendaCalendarStorage   calendarStorage;

  private AgendaEventServiceImpl  eventService;

  @BeforeEach
  void setUp() {
    IdentityManager identityManager = mock(IdentityManager.class);
    SpaceService spaceService = mock(SpaceService.class);
    Identity user = new Identity(OrganizationIdentityProvider.NAME, "john");
    user.setId(String.valueOf(USER));
    when(identityManager.getIdentity(String.valueOf(USER))).thenReturn(user);
    Identity spaceIdentity = new Identity(SpaceIdentityProvider.NAME, "team");
    spaceIdentity.setId(String.valueOf(SPACE));
    when(identityManager.getIdentity(String.valueOf(SPACE))).thenReturn(spaceIdentity);
    Identity stranger = new Identity(OrganizationIdentityProvider.NAME, "mary");
    stranger.setId(String.valueOf(STRANGER));
    when(identityManager.getIdentity(String.valueOf(STRANGER))).thenReturn(stranger);
    when(identityManager.getOrCreateIdentity(SpaceIdentityProvider.NAME, "team")).thenReturn(spaceIdentity);
    Space space = new Space();
    space.setPrettyName("team");
    when(spaceService.getSpaceByPrettyName("team")).thenReturn(space);
    when(spaceService.canViewSpace(space, "john")).thenReturn(true);
    when(spaceService.getMemberSpaces("john")).thenReturn(new ListAccess<Space>() {
      @Override
      public Space[] load(int offset, int limit) {
        return new Space[] { space };
      }

      @Override
      public int getSize() {
        return 1;
      }
    });

    InitParams initParams = mock(InitParams.class);
    ValuesParam colors = new ValuesParam();
    colors.setValues(new ArrayList<>(List.of("#000000")));
    when(initParams.getValuesParam("defaultColors")).thenReturn(colors);
    calendarStorage = mock(AgendaCalendarStorage.class);
    stored(SPACE_CALENDAR, SPACE);
    stored(USER_CALENDAR, USER);
    stored(INVITED_CALENDAR, STRANGER);
    stored(ATTENDED_CALENDAR, STRANGER);
    stored(OTHER_CALENDAR, STRANGER);
    stored(SUBSCRIBED_CALENDAR, SPACE);
    stored(GONE_CALENDAR, GONE_OWNER);

    eventStorage = mock(AgendaEventStorage.class);
    eventService = new AgendaEventServiceImpl(new AgendaCalendarServiceImpl(calendarStorage,
                                                                            identityManager,
                                                                            spaceService,
                                                                            initParams),
                                              mock(AgendaEventAttendeeService.class),
                                              mock(AgendaEventConferenceService.class),
                                              mock(AgendaEventReminderService.class),
                                              mock(AgendaRemoteEventService.class),
                                              mock(AgendaEventDatePollService.class),
                                              mock(AgendaSearchConnector.class),
                                              eventStorage,
                                              identityManager,
                                              spaceService,
                                              mock(ListenerService.class),
                                              mock(MetadataService.class));
  }

  /**
   * With nothing pending, the number costs the one read of the calendars, with
   * no owner named as null or as the empty list the REST layer passes.
   *
   * @throws Exception never
   */
  @Test
  void theNumberIsZeroAfterOneReadWhenNothingIsPending() throws Exception {
    assertEquals(0, eventService.countPendingEvents(null, USER));

    verify(eventStorage).getPendingEventCalendars(USER, ATTENDEE_IDS);
    verifyNoMoreInteractions(eventStorage);

    assertEquals(0, eventService.countPendingEvents(Collections.emptyList(), USER));
    verify(eventStorage, times(2)).getPendingEventCalendars(USER, ATTENDEE_IDS);
    verifyNoMoreInteractions(eventStorage);
    verifyNoInteractions(calendarStorage);
  }

  /**
   * With nothing pending, the list is empty after the one read of the
   * calendars.
   *
   * @throws Exception never
   */
  @Test
  void theListIsEmptyAfterOneReadWhenNothingIsPending() throws Exception {
    assertTrue(eventService.getPendingEvents(null, USER, ZoneOffset.UTC, 0, 10).isEmpty());

    verify(eventStorage).getPendingEventCalendars(USER, ATTENDEE_IDS);
    verifyNoMoreInteractions(eventStorage);
    verifyNoInteractions(calendarStorage);
  }

  /**
   * With owners named, they select the events: no calendar is read.
   *
   * @throws Exception never
   */
  @Test
  void namedOwnersReadNoCalendar() throws Exception {
    List<Long> ownerIds = List.of(SPACE);
    when(eventStorage.countPendingEvents(USER, ownerIds, ATTENDEE_IDS)).thenReturn(3L);

    assertEquals(3, eventService.countPendingEvents(ownerIds, USER));
    eventService.getPendingEvents(ownerIds, USER, ZoneOffset.UTC, 0, 10);

    verify(eventStorage).countPendingEvents(USER, ownerIds, ATTENDEE_IDS);
    verify(eventStorage).getPendingEventIds(USER, ownerIds, ATTENDEE_IDS, null, 0, 10);
    verifyNoMoreInteractions(eventStorage);
    verifyNoInteractions(calendarStorage);
  }

  /**
   * A calendar counts when it is one of the user or of a space and no feed
   * fills it, when the user is invited by name to one of its pending events, or
   * when the user attends one of its events. The last is asked once, of the
   * calendars the two others left, and the number is the sum of those counted.
   *
   * @throws Exception never
   */
  @Test
  void aCalendarCountsInOneOfThreeWays() throws Exception {
    pending(pending(SPACE_CALENDAR, SPACE, false, 1, false),
            pending(INVITED_CALENDAR, STRANGER, false, 2, true),
            pending(ATTENDED_CALENDAR, STRANGER, false, 4, false),
            pending(OTHER_CALENDAR, STRANGER, false, 8, false),
            pending(SUBSCRIBED_CALENDAR, SPACE, true, 16, false),
            pending(USER_CALENDAR, USER, false, 32, false));
    List<Long> left = List.of(ATTENDED_CALENDAR, OTHER_CALENDAR, SUBSCRIBED_CALENDAR);
    when(eventStorage.getAttendedCalendarIds(USER, left)).thenReturn(List.of(ATTENDED_CALENDAR));

    assertEquals(1 + 2 + 4 + 32, eventService.countPendingEvents(null, USER));

    verify(eventStorage).getPendingEventCalendars(USER, ATTENDEE_IDS);
    verify(eventStorage).getAttendedCalendarIds(USER, left);
    verifyNoMoreInteractions(eventStorage);

    eventService.getPendingEvents(null, USER, ZoneOffset.UTC, 0, 10);

    verify(eventStorage).getPendingEventIds(USER,
                                            null,
                                            ATTENDEE_IDS,
                                            List.of(SPACE_CALENDAR, INVITED_CALENDAR, ATTENDED_CALENDAR, USER_CALENDAR),
                                            0,
                                            10);
  }

  /**
   * When every calendar of the pending events counts by its owner or by an
   * invitation by name, the calendars the user attends aren't asked.
   *
   * @throws Exception never
   */
  @Test
  void theAttendedCalendarsAreAskedOnlyForTheOnesLeft() throws Exception {
    pending(pending(SPACE_CALENDAR, SPACE, false, 1, false), pending(INVITED_CALENDAR, STRANGER, false, 1, true));

    assertEquals(2, eventService.countPendingEvents(null, USER));

    verify(eventStorage).getPendingEventCalendars(USER, ATTENDEE_IDS);
    verifyNoMoreInteractions(eventStorage);
  }

  /**
   * A calendar whose owner no longer exists is neither counted nor listed.
   *
   * @throws Exception never
   */
  @Test
  void aCalendarWhoseOwnerNoLongerExistsIsLeftOut() throws Exception {
    pending(pending(SPACE_CALENDAR, SPACE, false, 1, false), pending(GONE_CALENDAR, GONE_OWNER, false, 2, true));

    assertEquals(1, eventService.countPendingEvents(null, USER));
    eventService.getPendingEvents(null, USER, ZoneOffset.UTC, 0, 10);

    verify(eventStorage).getPendingEventIds(USER, null, ATTENDEE_IDS, List.of(SPACE_CALENDAR), 0, 10);
  }

  /**
   * When each calendar of the pending events is left out, no event is read.
   *
   * @throws Exception never
   */
  @Test
  void noEventIsReadWhenNoCalendarCounts() throws Exception {
    pending(pending(OTHER_CALENDAR, STRANGER, false, 1, false));

    assertEquals(0, eventService.countPendingEvents(null, USER));
    assertTrue(eventService.getPendingEvents(null, USER, ZoneOffset.UTC, 0, 10).isEmpty());

    verify(eventStorage, times(2)).getPendingEventCalendars(USER, ATTENDEE_IDS);
    verify(eventStorage, times(2)).getAttendedCalendarIds(USER, List.of(OTHER_CALENDAR));
    verify(eventStorage, never()).getPendingEventIds(USER, null, ATTENDEE_IDS, List.of(), 0, 10);
    verifyNoMoreInteractions(eventStorage);
  }

  private void pending(PendingEventCalendar... calendars) {
    when(eventStorage.getPendingEventCalendars(USER, ATTENDEE_IDS)).thenReturn(List.of(calendars));
  }

  private static PendingEventCalendar pending(long calendarId,
                                              long ownerId,
                                              boolean subscription,
                                              long eventCount,
                                              boolean userInvited) {
    return new PendingEventCalendar(calendarId, ownerId, subscription, eventCount, userInvited);
  }

  private void stored(long id, long ownerId) {
    when(calendarStorage.getCalendarById(id)).thenAnswer(invocation -> calendar(id, ownerId));
  }

  private static Calendar calendar(long id, long ownerId) {
    Calendar calendar = new Calendar();
    calendar.setId(id);
    calendar.setOwnerId(ownerId);
    calendar.setName("Calendar " + id);
    return calendar;
  }

}
