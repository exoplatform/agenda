/**
 * Copyright (C) 2025 eXo Platform SAS.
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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import java.time.ZoneOffset;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.ArgumentCaptor;

import org.exoplatform.social.core.space.SpaceUtils;
import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.constant.EventRecurrenceFrequency;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.constant.ReminderPeriodType;
import org.exoplatform.agenda.mcp.model.AgendaEventAttendeeModel;
import org.exoplatform.agenda.mcp.model.AgendaEventCollectionModel;
import org.exoplatform.agenda.mcp.model.AgendaEventModel;
import org.exoplatform.agenda.mcp.model.AvailabilityModel;
import org.exoplatform.agenda.mcp.model.ConferenceModel;
import org.exoplatform.agenda.mcp.model.ConflictsModel;
import org.exoplatform.agenda.mcp.model.DatePollModel;
import org.exoplatform.agenda.mcp.model.ScheduleConflictEventModel;
import org.exoplatform.agenda.mcp.model.ScheduleConflictsModel;
import org.exoplatform.agenda.mcp.model.TimeBlockModel;
import org.exoplatform.agenda.model.AgendaUserSettings;
import org.exoplatform.agenda.model.Calendar;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventAttendeeList;
import org.exoplatform.agenda.model.EventRecurrence;
import org.exoplatform.agenda.model.EventConference;
import org.exoplatform.agenda.model.EventOccurrence;
import org.exoplatform.agenda.model.EventDateOption;
import org.exoplatform.agenda.model.EventReminder;
import org.exoplatform.agenda.model.EventSearchResult;
import org.exoplatform.agenda.model.EventSeatCounts;
import org.exoplatform.agenda.model.AgendaEventModification;
import org.exoplatform.agenda.constant.AvailabilitySharing;
import org.exoplatform.agenda.constant.AgendaEventModificationType;
import org.exoplatform.agenda.service.AgendaAvailabilityServiceImpl;
import org.exoplatform.agenda.service.AgendaCalendarService;
import org.exoplatform.agenda.service.AgendaEventAttendeeService;
import org.exoplatform.agenda.service.AgendaEventConferenceService;
import org.exoplatform.agenda.service.AgendaEventConferenceServiceImpl;
import org.exoplatform.agenda.service.AgendaEventService;
import org.exoplatform.agenda.service.AgendaScheduleConflictServiceImpl;
import org.exoplatform.agenda.service.AgendaUserSettingsService;
import org.exoplatform.agenda.storage.AgendaEventConferenceStorage;
import org.exoplatform.agenda.util.ConferenceLinkSchemeTest;
import org.exoplatform.agenda.util.NotificationUtils;
import org.exoplatform.commons.api.settings.SettingService;
import org.exoplatform.commons.exception.ObjectNotFoundException;
import org.exoplatform.portal.config.UserACL;
import org.exoplatform.portal.config.UserPortalConfigService;
import org.exoplatform.services.listener.ListenerService;
import org.exoplatform.social.core.identity.model.Identity;
import org.exoplatform.social.core.manager.IdentityManager;
import org.exoplatform.social.core.profileproperty.ProfilePropertyService;
import io.meeds.portal.permlink.model.PermanentLinkObject;
import io.meeds.portal.permlink.service.PermanentLinkService;
import io.meeds.mcp.server.util.McpToolUtils;
import io.meeds.social.timezone.service.UserTimeZoneService;
import io.meeds.social.translation.service.TranslationService;
import io.meeds.mcp.server.model.ActingIdentity;


class AgendaEventMcpToolTest {

  private static final String                USERNAME         = "testuser1";

  private static final long                  USER_IDENTITY_ID = 5L;

  private static final long                  OTHER_IDENTITY_ID = 6L;

  private static final long                  EVENT_ID         = 42L;

  private static final long                  SPACE_ID         = 7L;

  private static final long                  CALENDAR_ID      = 500L;

  private static final long                  OWNER_IDENTITY_ID = 900L;

  private static final String                SPACE_PRETTY_NAME = "eva-space";

  private static final ZonedDateTime         START            = ZonedDateTime.of(2026, 7, 20, 9, 0, 0, 0, ZoneOffset.UTC);

  private static final ZonedDateTime         END              = ZonedDateTime.of(2026, 7, 20, 10, 0, 0, 0, ZoneOffset.UTC);

  /** A start to come, at nine: people are told of nothing already over. */
  private static final ZonedDateTime         NEXT_START       = ZonedDateTime.now(ZoneOffset.UTC).plusDays(30).withHour(9).withMinute(0).withSecond(0).withNano(0);

  private static final ZonedDateTime         NEXT_END         = NEXT_START.plusHours(1);

  private static final String                WINDOW_START_TEXT = "2026-07-20T00:00:00Z";

  private static final String                WINDOW_END_TEXT  = "2026-07-21T00:00:00Z";

  private AgendaCalendarService              agendaCalendarService;

  private AgendaEventService                 agendaEventService;

  private AgendaEventConferenceService       agendaEventConferenceService;

  private AgendaEventAttendeeService         agendaEventAttendeeService;

  private org.exoplatform.agenda.service.AgendaEventDatePollService agendaEventDatePollService;

  private org.exoplatform.agenda.service.AgendaEventReminderService agendaEventReminderService;

  private AgendaUserSettingsService          agendaUserSettingsService;

  private UserPortalConfigService            portalConfigService;

  private ProfilePropertyService             profilePropertyService;

  private PermanentLinkService               permanentLinkService;

  private TranslationService                 translationService;

  private IdentityManager                    identityManager;

  private org.exoplatform.social.core.space.spi.SpaceService spaceService;

  private UserACL                            userAcl;

  private AgendaEventMcpTool                 tool;

  private Identity                           currentUserIdentityMock;

  private Long                               scopeSpaceId;

  private boolean                            scopeUnreadable;

  private final UserTimeZoneService userTimeZoneService = Mockito.mock(UserTimeZoneService.class);

  @BeforeEach
  void setUp() throws Exception {
    when(userTimeZoneService.getUserTimeZone(USERNAME)).thenReturn("UTC");
    agendaCalendarService = Mockito.mock(AgendaCalendarService.class);
    agendaEventService = Mockito.mock(AgendaEventService.class);
    agendaEventConferenceService = Mockito.mock(AgendaEventConferenceService.class);
    agendaEventAttendeeService = Mockito.mock(AgendaEventAttendeeService.class);
    // A read of one event fills its seats, as the service counts them
    when(agendaEventAttendeeService.getSeatCounts(anyLong(), any(), anyLong())).thenReturn(new EventSeatCounts(0, 0, null));
    agendaEventDatePollService = Mockito.mock(org.exoplatform.agenda.service.AgendaEventDatePollService.class);
    agendaEventReminderService = Mockito.mock(org.exoplatform.agenda.service.AgendaEventReminderService.class);
    agendaUserSettingsService = Mockito.mock(AgendaUserSettingsService.class);
    portalConfigService = Mockito.mock(UserPortalConfigService.class);
    profilePropertyService = Mockito.mock(ProfilePropertyService.class);
    permanentLinkService = Mockito.mock(PermanentLinkService.class);
    translationService = Mockito.mock(TranslationService.class);
    identityManager = Mockito.mock(IdentityManager.class);
    spaceService = Mockito.mock(org.exoplatform.social.core.space.spi.SpaceService.class);
    userAcl = Mockito.mock(UserACL.class);

    currentUserIdentityMock = Mockito.mock(Identity.class);
    when(currentUserIdentityMock.getIdentityId()).thenReturn(USER_IDENTITY_ID);
    when(identityManager.getOrCreateUserIdentity(USERNAME)).thenReturn(currentUserIdentityMock);

    org.exoplatform.services.security.Identity aclIdentity =
                                                           Mockito.mock(org.exoplatform.services.security.Identity.class);

    when(agendaUserSettingsService.getAgendaUserSettings(USER_IDENTITY_ID)).thenReturn(new AgendaUserSettings());
    // Nobody shares their busy time here: these tests exercise the tools as
    // glue, and the sharing rule itself is pinned in
    // AgendaAvailabilityServiceImplTest. Left unstubbed, every gate decision
    // would rest on a mock's null.
    when(agendaUserSettingsService.getAvailabilitySharing(anyLong())).thenReturn(AvailabilitySharing.NOBODY);

    when(identityManager.getIdentity(String.valueOf(USER_IDENTITY_ID))).thenReturn(currentUserIdentityMock);
    when(currentUserIdentityMock.getId()).thenReturn(String.valueOf(USER_IDENTITY_ID));
    when(currentUserIdentityMock.isUser()).thenReturn(true);

    tool = new AgendaEventMcpTool(agendaCalendarService,
                                  agendaEventService,
                                  new AgendaAvailabilityServiceImpl(agendaEventService,
                                                                    identityManager,
                                                                    spaceService,
                                                                    agendaUserSettingsService),
                                  new AgendaScheduleConflictServiceImpl(agendaEventService, agendaEventAttendeeService),
                                  agendaEventConferenceService,
                                  agendaEventAttendeeService,
                                  agendaEventDatePollService,
                                  agendaEventReminderService,
                                  Mockito.mock(org.exoplatform.agenda.service.AgendaRemoteEventService.class),
                                  agendaUserSettingsService,
                                  portalConfigService,
                                  profilePropertyService,
                                  permanentLinkService,
                                  translationService,
                                  identityManager,
                                  spaceService,
                                  userAcl,
                                  new AgendaMeetingZone(userTimeZoneService)) {
      @Override
      public String getCurrentUserName() {
        return USERNAME;
      }

      @Override
      public org.exoplatform.services.security.Identity getCurrentUserAclIdentity() {
        return aclIdentity;
      }

      @Override
      public Locale getCurrentUserLocale() {
        return Locale.ENGLISH;
      }

      @Override
      protected Long getScopeSpaceId() {
        if (scopeUnreadable) {
          throw new IllegalStateException("No acting identity");
        }
        return scopeSpaceId;
      }
    };
  }

  // --- get_agenda_events ---------------------------------------------------

  @Test
  void getAgendaEventsReturnsEmptyCollection() throws Exception {
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID), any()))
                                                                                             .thenReturn(Collections.emptyList());

    AgendaEventCollectionModel model = tool.getAgendaEvents(null, null, null, null);

    assertNotNull(model);
    assertEquals(0, model.getEvents().size());
    // a default limit is applied when no end date/limit is provided
    assertEquals(10, model.getUsedLimit());
  }

  // --- get_agenda_event_by_id ----------------------------------------------

  @Test
  void getAgendaEventByIdNotFoundFails() throws Exception {
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(null);
    assertThrows(ObjectNotFoundException.class, () -> tool.getAgendaEventById(EVENT_ID));
  }

  // --- create_agenda_event -------------------------------------------------

  @Test
  void createAgendaEventWithoutSpaceGoesToThePersonalCalendar() throws Exception {
    long personalCalendarId = 77L;
    Calendar personal = new Calendar();
    personal.setId(personalCalendarId);
    personal.setOwnerId(USER_IDENTITY_ID);
    when(agendaCalendarService.getOrCreateCalendarByOwnerId(USER_IDENTITY_ID)).thenReturn(personal);
    when(agendaCalendarService.getCalendarById(personalCalendarId)).thenReturn(personal);
    Event created = buildEvent(700L, personalCalendarId, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.createEvent(any(), any(), any(), any(), any(), any(), anyBoolean(), eq(USER_IDENTITY_ID))).thenReturn(created);

    AgendaEventModel model = tool.createAgendaEvent(null, "Reminder", null, null, "2026-07-20T09:00:00Z", "2026-07-20T09:30:00Z",
                                                    null, null, null, null, null, null, " ");

    assertNotNull(model);
    assertEquals(0L, model.getSpaceId(), "a personal event belongs to no space");
    verify(agendaEventService).createEvent(argThat(e -> e.getCalendarId() == personalCalendarId && e.getCreatorId() == USER_IDENTITY_ID),
                                           any(),
                                           any(),
                                           any(),
                                           any(),
                                           any(),
                                           anyBoolean(),
                                           eq(USER_IDENTITY_ID));
    verify(spaceService, never()).getSpaceById(anyLong());
    verify(userAcl, never()).hasPermission(any(), any(), any(), any(org.exoplatform.services.security.Identity.class));
  }

  @Test
  void createAgendaEventWithoutPermissionFails() throws Exception {
    when(userAcl.hasPermission(any(),
                               eq(String.valueOf(SPACE_ID)),
                               any(),
                               any(org.exoplatform.services.security.Identity.class))).thenReturn(false);
    assertThrows(IllegalAccessException.class,
                 () -> tool.createAgendaEvent(SPACE_ID, "summary", null, null, null, null, null, null, null, null, null, null, null));
  }

  // --- update_agenda_event -------------------------------------------------

  @Test
  void updateAgendaEventWithoutEventIdFails() throws Exception {
    assertThrows(IllegalArgumentException.class,
                 () -> tool.updateAgendaEvent(null, "summary", null, null, null, null, null, null, null, null, null, null));
  }

  @Test
  void updateAgendaEventWithoutPermissionFails() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(false);
    assertThrows(IllegalAccessException.class,
                 () -> tool.updateAgendaEvent(EVENT_ID, "summary", null, null, null, null, null, null, null, null, null, null));
  }

  // --- delete_agenda_event -------------------------------------------------

  @Test
  void deleteAgendaEventWithoutEventIdFails() throws Exception {
    assertThrows(IllegalArgumentException.class, () -> tool.deleteAgendaEvent(null));
  }

  @Test
  void deleteAgendaEventWithoutPermissionFails() throws Exception {
    when(userAcl.hasDeletePermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(false);
    assertThrows(IllegalAccessException.class, () -> tool.deleteAgendaEvent(EVENT_ID));
    verify(agendaEventService, never()).deleteEventById(anyLong(), anyLong());
  }

  @Test
  void deleteAgendaEventSucceeds() throws Exception {
    when(userAcl.hasDeletePermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    tool.deleteAgendaEvent(EVENT_ID);
    verify(agendaEventService, times(1)).deleteEventById(EVENT_ID, USER_IDENTITY_ID);
  }

  // --- accept / decline / cancel -------------------------------------------

  @Test
  void acceptAgendaEventInvitationWithoutPermissionFails() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(false);
    assertThrows(IllegalAccessException.class, () -> tool.acceptAgendaEventInvitation(EVENT_ID));
  }

  @Test
  void acceptAgendaEventInvitationSucceeds() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event fetched = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(fetched);

    AgendaEventModel model = tool.acceptAgendaEventInvitation(EVENT_ID);

    assertNotNull(model);
    verify(agendaEventAttendeeService, times(1)).sendEventResponse(EVENT_ID,
                                                                   USER_IDENTITY_ID,
                                                                   EventAttendeeResponse.ACCEPTED);
  }

  @Test
  void declineAgendaEventInvitationSucceeds() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    tool.declineAgendaEventInvitation(EVENT_ID, null);
    verify(agendaEventAttendeeService, times(1)).sendEventResponse(EVENT_ID,
                                                                   USER_IDENTITY_ID,
                                                                   EventAttendeeResponse.DECLINED);
  }

  /**
   * A cancellation without a date, which an approval given when it declined the
   * event may still cover, changes nothing for anybody.
   */
  @Test
  void cancelAgendaEventWithoutADateChangesNothing() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    String notAllowed = assertThrows(IllegalArgumentException.class, () -> tool.cancelAgendaEvent(EVENT_ID, null)).getMessage();
    // An event that is gone, or that the user can't read
    String gone = assertThrows(IllegalArgumentException.class, () -> tool.cancelAgendaEvent(EVENT_ID + 1, null)).getMessage();
    assertTrue(gone.contains("no date was given"), gone);
    assertTrue(notAllowed.contains("only decline it for themselves"), notAllowed);
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    String noDate = assertThrows(IllegalArgumentException.class, () -> tool.cancelAgendaEvent(EVENT_ID, " ")).getMessage();
    assertTrue(noDate.contains("no date was given"), noDate);
    for (String message : List.of(notAllowed, noDate)) {
      assertFalse(message.contains("_agenda_"), "people read it: no tool name");
    }
    verifyNoInteractions(agendaEventAttendeeService);
    verify(agendaEventService, never()).deleteEventById(anyLong(), anyLong());
    verify(agendaEventService, never()).updateEventFields(anyLong(), any(), anyBoolean(), anyBoolean(), anyLong());
  }

  /** A date of a series with a row of its own is cancelled there, never deleted. */
  @Test
  void deleteAgendaEventCancelsAStoredDate() throws Exception {
    when(userAcl.hasDeletePermission(any(), eq(String.valueOf(99L)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    Event date = buildEvent(99L, CALENDAR_ID, NEXT_START, NEXT_END, EventStatus.CONFIRMED);
    date.setParentId(EVENT_ID);
    date.setOccurrence(new EventOccurrence(NEXT_START, true, false));
    when(agendaEventService.getEventById(eq(99L), any(), eq(USER_IDENTITY_ID))).thenReturn(date);
    when(agendaEventAttendeeService.getEventAttendees(99L)).thenReturn(new EventAttendeeList(List.of(attendee(USER_IDENTITY_ID),
                                                                                                      attendee(OTHER_IDENTITY_ID))));
    tool.deleteAgendaEvent(99L);
    verify(agendaEventService, never()).deleteEventById(anyLong(), anyLong());
    verify(agendaEventService).updateEventFields(99L, Map.of("status", List.of("CANCELLED")), false, false, USER_IDENTITY_ID);
    verify(agendaEventAttendeeService).sendInvitations(eq(date), any(), argThat(m -> m.hasModification(AgendaEventModificationType.DELETED)));
  }

  @Test
  void cancelSingleOccurrenceMaterializesExceptionalAndCancelsIt() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    Event exceptional = Mockito.mock(Event.class);
    when(exceptional.getId()).thenReturn(99L);
    when(agendaEventService.saveEventExceptionalOccurrence(eq(EVENT_ID), any())).thenReturn(exceptional);
    stubSeriesDate(START);

    tool.cancelAgendaEvent(EVENT_ID, "2026-07-20T09:00:00Z");

    // Cancelling one occurrence must NOT decline (which used to drop this-and-future)
    verify(agendaEventAttendeeService, never()).sendUpcomingEventResponse(anyLong(), any(), anyLong(), any());
    verify(agendaEventService, times(1)).saveEventExceptionalOccurrence(eq(EVENT_ID), any());
    verify(agendaEventService, times(1)).updateEventFields(eq(99L),
                                                           eq(java.util.Collections.singletonMap("status",
                                                                                                 java.util.Collections.singletonList("CANCELLED"))),
                                                           eq(false),
                                                           eq(false),
                                                           eq(USER_IDENTITY_ID));
  }

  // --- invite_users / invite_space -----------------------------------------

  @Test
  void inviteUsersToAgendaEventWithoutAttendeesFails() throws Exception {
    assertThrows(IllegalArgumentException.class,
                 () -> tool.inviteUsersToAgendaEvent(EVENT_ID, Collections.emptyList()));
  }

  @Test
  void inviteUsersToAgendaEventWithoutPermissionFails() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(false);
    assertThrows(IllegalAccessException.class,
                 () -> tool.inviteUsersToAgendaEvent(EVENT_ID, List.of("john")));
  }

  @Test
  void inviteSpaceToAgendaEventWithoutSpaceIdFails() throws Exception {
    assertThrows(IllegalArgumentException.class, () -> tool.inviteSpaceToAgendaEvent(EVENT_ID, null));
  }

  @Test
  void inviteSpaceToAgendaEventWithoutPermissionFails() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(false);
    assertThrows(IllegalAccessException.class, () -> tool.inviteSpaceToAgendaEvent(EVENT_ID, SPACE_ID));
  }

  // --- new scheduling tools ------------------------------------------------

  @Test
  void createDatePollWithoutSlotsFails() throws Exception {
    when(userAcl.hasPermission(any(),
                               eq(String.valueOf(SPACE_ID)),
                               any(),
                               any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    assertThrows(IllegalArgumentException.class,
                 () -> tool.createDatePoll(SPACE_ID, "poll", Collections.emptyList(), null, null, false, null));
  }

  @Test
  void createAgendaEventResolvesSpaceByName() throws Exception {
    // A space name (no space_id) must resolve to the space; here permission is denied on the resolved id, which proves
    // the name was resolved to SPACE_ID and the flow proceeded to the space create-permission check.
    org.exoplatform.social.core.space.model.Space space = Mockito.mock(org.exoplatform.social.core.space.model.Space.class);
    when(space.getSpaceId()).thenReturn(SPACE_ID);
    when(spaceService.getSpaceByPrettyName("EVA Space")).thenReturn(space);
    when(spaceService.isMember(space, USERNAME)).thenReturn(true);
    when(userAcl.hasPermission(any(),
                               eq(String.valueOf(SPACE_ID)),
                               any(),
                               any(org.exoplatform.services.security.Identity.class))).thenReturn(false);
    assertThrows(IllegalAccessException.class,
                 () -> tool.createAgendaEvent(null, "summary", null, null, "2026-07-20T14:00:00Z", "2026-07-20T15:00:00Z",
                                              null, null, null, null, null, null, "EVA Space"));
  }

  @Test
  void createDatePollResolvesSpaceByName() throws Exception {
    // A date poll given only a space NAME (space_id == null) must build its event on the RESOLVED space id, not on the
    // raw null spaceId. Pre-fix the event was built with getSpaceCalendarId(spaceId) which auto-unboxed the null Long to
    // an NPE; post-fix it uses getSpaceCalendarId(resolvedSpaceId == SPACE_ID). We prove the resolved id flowed through
    // by leaving getSpaceById(SPACE_ID) unstubbed: post-fix that yields a controlled ObjectNotFoundException on id 7
    // (NOT an NPE), whereas the pre-fix code throws NPE here.
    org.exoplatform.social.core.space.model.Space space = Mockito.mock(org.exoplatform.social.core.space.model.Space.class);
    when(space.getSpaceId()).thenReturn(SPACE_ID);
    when(spaceService.getSpaceByPrettyName("EVA Space")).thenReturn(space);
    when(spaceService.isMember(space, USERNAME)).thenReturn(true);
    when(userAcl.hasPermission(any(),
                               eq(String.valueOf(SPACE_ID)),
                               any(),
                               any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    ObjectNotFoundException ex =
                              assertThrows(ObjectNotFoundException.class,
                                           () -> tool.createDatePoll(null,
                                                                     "poll",
                                                                     List.of("2026-07-20T14:00:00Z|2026-07-20T15:00:00Z"),
                                                                     null,
                                                                     null,
                                                                     false,
                                                                     "EVA Space"));
    // The resolved space id (7) reached getSpaceCalendarId -> getSpaceById, proving no NPE and correct resolution.
    assertTrue(ex.getMessage().contains(String.valueOf(SPACE_ID)));
    verify(spaceService).getSpaceById(SPACE_ID);
  }

  @Test
  void getDatePollResultsWithoutEventIdFails() {
    assertThrows(IllegalArgumentException.class, () -> tool.getDatePollResults(0L));
  }

  @Test
  void confirmDatePollWithoutOptionIdFails() {
    assertThrows(IllegalArgumentException.class, () -> tool.confirmDatePoll(null));
  }

  @Test
  void getAvailabilityWithoutUsernamesFails() {
    assertThrows(IllegalArgumentException.class, () -> tool.getAvailability(Collections.emptyList(), "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", null));
  }

  @Test
  void suggestMeetingTimeWithoutDurationFails() {
    assertThrows(IllegalArgumentException.class,
                 () -> tool.suggestMeetingTime(List.of("john"), 0, "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", null, null));
  }

  @Test
  void respondToAgendaEventWithInvalidResponseFails() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    assertThrows(IllegalArgumentException.class, () -> tool.respondToAgendaEvent(EVENT_ID, "MAYBE", null));
  }

  @Test
  void setEventConferenceWithoutPermissionFails() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(false);
    assertThrows(IllegalAccessException.class, () -> tool.setEventConference(EVENT_ID, "https://meet.example/x", null));
  }

  @Test
  void searchAgendaEventsWithoutQueryFails() {
    assertThrows(IllegalArgumentException.class, () -> tool.searchAgendaEvents(" ", null, null, null));
  }

  // --- test helpers ----------------------------------------------------------

  /** Stubs the space <-> calendar <-> owner-identity chain used by both getSpaceCalendarId and getCalendarSpaceId. */
  private org.exoplatform.social.core.space.model.Space stubSpaceCalendarChain(long spaceId,
                                                                               String prettyName,
                                                                               long ownerIdentityId,
                                                                               long calendarId) {
    org.exoplatform.social.core.space.model.Space space = Mockito.mock(org.exoplatform.social.core.space.model.Space.class);
    when(space.getSpaceId()).thenReturn(spaceId);
    when(space.getPrettyName()).thenReturn(prettyName);
    when(space.getDisplayName()).thenReturn(prettyName);
    when(spaceService.getSpaceById(spaceId)).thenReturn(space);
    when(spaceService.getSpaceByPrettyName(prettyName)).thenReturn(space);

    Identity ownerIdentity = Mockito.mock(Identity.class);
    when(ownerIdentity.getIdentityId()).thenReturn(ownerIdentityId);
    when(ownerIdentity.getRemoteId()).thenReturn(prettyName);
    when(identityManager.getOrCreateSpaceIdentity(prettyName)).thenReturn(ownerIdentity);
    when(identityManager.getIdentity(ownerIdentityId)).thenReturn(ownerIdentity);

    Calendar calendar = new Calendar();
    calendar.setId(calendarId);
    calendar.setOwnerId(ownerIdentityId);
    when(agendaCalendarService.getOrCreateCalendarByOwnerId(ownerIdentityId)).thenReturn(calendar);
    when(agendaCalendarService.getCalendarById(calendarId)).thenReturn(calendar);
    return space;
  }

  /** Builds a real Event with creatorId=0 (so toAgendaEventModel's getUserModel short-circuits to null, no UI lookup). */
  private Event buildEvent(long id, long calendarId, ZonedDateTime start, ZonedDateTime end, EventStatus status) {
    Event event = new Event();
    event.setId(id);
    event.setCalendarId(calendarId);
    event.setCreatorId(0L);
    event.setStart(start);
    event.setEnd(end);
    event.setStatus(status);
    event.setSummary("summary");
    return event;
  }

  // --- decline / cancel guard clauses -----------------------------------------

  @Test
  void declineAgendaEventInvitationWithoutEventIdFails() {
    assertThrows(IllegalArgumentException.class, () -> tool.declineAgendaEventInvitation(null, null));
  }

  @Test
  void declineAgendaEventInvitationWithoutPermissionFails() {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(false);
    assertThrows(IllegalAccessException.class, () -> tool.declineAgendaEventInvitation(EVENT_ID, null));
  }

  @Test
  void declineAgendaEventInvitationWithOccurrenceIdSucceeds() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);

    tool.declineAgendaEventInvitation(EVENT_ID, "2026-07-20T09:00:00Z");

    verify(agendaEventAttendeeService,
          times(1)).sendUpcomingEventResponse(eq(EVENT_ID), any(), eq(USER_IDENTITY_ID), eq(EventAttendeeResponse.DECLINED));
    verify(agendaEventAttendeeService, never()).sendEventResponse(anyLong(), anyLong(), any());
  }

  @Test
  void cancelAgendaEventWithoutEventIdFails() {
    assertThrows(IllegalArgumentException.class, () -> tool.cancelAgendaEvent(null, null));
  }

  @Test
  void cancelSingleOccurrenceWithoutEditPermissionFails() {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(false);
    assertThrows(IllegalAccessException.class, () -> tool.cancelAgendaEvent(EVENT_ID, "2026-07-20T09:00:00Z"));
  }

  // --- create_agenda_event happy paths + conflicts ----------------------------

  @Test
  void createAgendaEventSucceedsWithRecurrenceCount() throws Exception {
    when(userAcl.hasPermission(any(),
                               eq(String.valueOf(SPACE_ID)),
                               any(),
                               any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event created = buildEvent(600L, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.createEvent(any(), any(), any(), any(), any(), any(), anyBoolean(), eq(USER_IDENTITY_ID)))
                                                                                                                     .thenReturn(created);

    AgendaEventModel model = tool.createAgendaEvent(SPACE_ID,
                                                    "Kickoff",
                                                    "desc",
                                                    "room 1",
                                                    "2026-07-20T09:00:00Z",
                                                    "2026-07-20T10:00:00Z",
                                                    null,
                                                    "daily",
                                                    2,
                                                    null,
                                                    5,
                                                    null,
                                                    null);

    assertNotNull(model);
    assertTrue(model.getConflicts().isAllAvailable());
    verify(agendaEventService,
          times(1)).createEvent(argThat(e -> e.getRecurrence() != null
                                              && e.getRecurrence().getFrequency() == EventRecurrenceFrequency.DAILY
                                              && e.getRecurrence().getInterval() == 2
                                              && e.getRecurrence().getCount() == 5),
                                any(),
                                any(),
                                any(),
                                any(),
                                any(),
                                anyBoolean(),
                                eq(USER_IDENTITY_ID));
  }

  @Test
  void createAgendaEventDetectsConflictsAndFailsWhenRequested() throws Exception {
    when(userAcl.hasPermission(any(),
                               eq(String.valueOf(SPACE_ID)),
                               any(),
                               any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);

    // Availability is readable by its owner only, so the acting user is the
    // one attendee whose clash can actually be detected here.
    when(currentUserIdentityMock.getRemoteId()).thenReturn(USERNAME);
    Event busyEvent = buildEvent(700L, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(List.of(busyEvent));

    Identity silentIdentity = Mockito.mock(Identity.class);
    when(silentIdentity.getIdentityId()).thenReturn(202L);
    when(identityManager.getOrCreateUserIdentity("silent.user")).thenReturn(silentIdentity);
    // identityManager.getIdentity("202") intentionally left unstubbed -> null -> "unresolved identity" branch

    Identity freeIdentity = Mockito.mock(Identity.class);
    when(freeIdentity.getIdentityId()).thenReturn(203L);
    when(freeIdentity.isUser()).thenReturn(true);
    when(freeIdentity.getId()).thenReturn("203");
    when(freeIdentity.getRemoteId()).thenReturn("free.user");
    when(identityManager.getOrCreateUserIdentity("free.user")).thenReturn(freeIdentity);
    when(identityManager.getIdentity("203")).thenReturn(freeIdentity);

    IllegalStateException ex =
                              assertThrows(IllegalStateException.class,
                                           () -> tool.createAgendaEvent(SPACE_ID,
                                                                        "Kickoff",
                                                                        null,
                                                                        null,
                                                                        "2026-07-20T09:00:00Z",
                                                                        "2026-07-20T10:00:00Z",
                                                                        List.of(USERNAME, "silent.user", "free.user"),
                                                                        null,
                                                                        null,
                                                                        null,
                                                                        null,
                                                                        true,
                                                                        null));
    assertTrue(ex.getMessage().contains("1"));
    verify(agendaEventService, never()).createEvent(any(), any(), any(), any(), any(), any(), anyBoolean(), anyLong());
  }

  @Test
  void conflictsReportBusyAndNameTheAttendeesThatCouldNotBeChecked() throws Exception {
    when(userAcl.hasPermission(any(),
                               eq(String.valueOf(SPACE_ID)),
                               any(),
                               any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    when(currentUserIdentityMock.getRemoteId()).thenReturn(USERNAME);

    // A TENTATIVE-status event is reported as busy like any other. The event
    // query behind free/busy filters on CONFIRMED, so a "tentative" clash
    // could never actually be produced and is no longer derived from a field
    // the query cannot vary.
    Event tentative = buildEvent(700L, CALENDAR_ID, START, END, EventStatus.TENTATIVE);
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(List.of(tentative));

    Identity colleague = Mockito.mock(Identity.class);
    when(colleague.getIdentityId()).thenReturn(400L);
    when(colleague.getId()).thenReturn("400");
    when(colleague.isUser()).thenReturn(true);
    when(colleague.getRemoteId()).thenReturn("colleague");
    when(identityManager.getOrCreateUserIdentity("colleague")).thenReturn(colleague);
    when(identityManager.getIdentity("400")).thenReturn(colleague);

    Event created = buildEvent(600L, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.createEvent(any(), any(), any(), any(), any(), any(), anyBoolean(), eq(USER_IDENTITY_ID)))
                                                                                                                     .thenReturn(created);

    AgendaEventModel model = tool.createAgendaEvent(SPACE_ID,
                                                    "Kickoff",
                                                    null,
                                                    null,
                                                    "2026-07-20T09:00:00Z",
                                                    "2026-07-20T10:00:00Z",
                                                    List.of(USERNAME, "colleague"),
                                                    null,
                                                    null,
                                                    null,
                                                    null,
                                                    null,
                                                    null);

    assertEquals(1, model.getConflicts().getConflicts().size());
    assertEquals("busy", model.getConflicts().getConflicts().get(0).getStatus());
    assertEquals(List.of("colleague"),
                 model.getConflicts().getNotDisclosed(),
                 "an attendee whose availability we may not read must be named, not assumed free");
    assertFalse(model.getConflicts().isAllAvailable());
  }

  @Test
  void createAgendaEventResolvesSpaceByDisplayNameViaMemberSpacesFallback() throws Exception {
    when(spaceService.getSpaceByPrettyName("Eva Team")).thenReturn(null);
    org.exoplatform.social.core.space.model.Space memberSpace =
                                                               Mockito.mock(org.exoplatform.social.core.space.model.Space.class);
    when(memberSpace.getSpaceId()).thenReturn(SPACE_ID);
    when(memberSpace.getDisplayName()).thenReturn("Eva Team");
    when(memberSpace.getPrettyName()).thenReturn("eva-team");
    @SuppressWarnings("unchecked")
    org.exoplatform.commons.utils.ListAccess<org.exoplatform.social.core.space.model.Space> memberSpaces =
                                                                                                          Mockito.mock(org.exoplatform.commons.utils.ListAccess.class);
    when(memberSpaces.getSize()).thenReturn(1);
    when(memberSpaces.load(0, 1)).thenReturn(new org.exoplatform.social.core.space.model.Space[] { memberSpace });
    when(spaceService.getMemberSpaces(USERNAME)).thenReturn(memberSpaces);
    when(userAcl.hasPermission(any(),
                               eq(String.valueOf(SPACE_ID)),
                               any(),
                               any(org.exoplatform.services.security.Identity.class))).thenReturn(false);

    assertThrows(IllegalAccessException.class,
                 () -> tool.createAgendaEvent(null,
                                              "summary",
                                              null,
                                              null,
                                              "2026-07-20T14:00:00Z",
                                              "2026-07-20T15:00:00Z",
                                              null,
                                              null,
                                              null,
                                              null,
                                              null,
                                              null,
                                              "Eva Team"));
  }

  // --- update_agenda_event happy paths -----------------------------------------

  @Test
  void updateAgendaEventUpdatesFieldsWithoutRecurrence() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event existing = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(existing);

    AgendaEventModel model =
                           tool.updateAgendaEvent(EVENT_ID, "New summary", null, null, null, null, null, null, null, null, null, null);

    assertNotNull(model);
    assertTrue(model.getConflicts().isAllAvailable());
    verify(agendaEventService,
          times(1)).updateEventFields(eq(EVENT_ID),
                                      eq(Collections.singletonMap("summary", Collections.singletonList("New summary"))),
                                      eq(false),
                                      eq(false),
                                      eq(USER_IDENTITY_ID));
    verify(agendaEventService, never()).updateEvent(any(), any(), any(), any(), any(), any(), anyBoolean(), anyLong());
  }

  /** A new time keeps the offset it is given with; without one, it is UTC, as the tool says. */
  @Test
  void updateAgendaEventPassesTheOffsetOfItsTimes() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event existing = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(existing);

    tool.updateAgendaEvent(EVENT_ID,
                           null,
                           null,
                           null,
                           "2026-12-28T21:00:00+09:00",
                           "2026-12-28T13:00:00",
                           null,
                           null,
                           null,
                           null,
                           null, null);

    verify(agendaEventService).updateEventFields(EVENT_ID,
                                                 Map.of("start",
                                                        Collections.singletonList("2026-12-28T21:00:00+09:00"),
                                                        "end",
                                                        Collections.singletonList("2026-12-28T13:00:00Z")),
                                                 false,
                                                 false,
                                                 USER_IDENTITY_ID);
  }

  /**
   * The invited people are told of a new time or place, and of nothing else: a
   * title, a description, or a value given again as it is stored (EXO-98649).
   */
  @Test
  void updateAgendaEventTellsOfANewTimeOrPlaceOnly() throws Exception {
    assertUpdateTells(true, null, "Another room", null, null);
    assertUpdateTells(true, null, null, rfc(NEXT_START.plusHours(1)), null);
    assertUpdateTells(true, null, null, null, rfc(NEXT_END.plusHours(1)));
    assertUpdateTells(true, "New title", null, rfc(NEXT_START.minusHours(1)), null);

    assertUpdateTells(false, "New title", null, null, null);
    assertUpdateTells(false, "New title", "Room", null, null);
    assertUpdateTells(false, null, null, rfc(NEXT_START), rfc(NEXT_END));
    // The same moment, written in another zone
    assertUpdateTells(false, null, null, rfc(NEXT_START.withZoneSameInstant(ZoneOffset.ofHours(9))), null);
  }

  /** With nobody else invited, there is nobody to tell. */
  @Test
  void updateAgendaEventTellsNobodyWhenTheUserIsAlone() throws Exception {
    stubStoredEventWith(attendee(USER_IDENTITY_ID));

    tool.updateAgendaEvent(EVENT_ID, null, null, "Another room", null, null, null, null, null, null, null, null);

    verify(agendaEventService).updateEventFields(eq(EVENT_ID), any(), eq(false), eq(false), eq(USER_IDENTITY_ID));
  }

  /** A new repetition is told, the stored one given again is not. */
  @Test
  void updateAgendaEventTellsOfANewRepetitionOnly() throws Exception {
    Event stored = stubStoredEventWith(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    stored.setRecurrence(weekly(1, null));
    updateRepetition("weekly", 1);
    verifySeriesUpdateTells(false);

    stored.setRecurrence(weekly(1, null));
    updateRepetition("weekly", 2);
    verifySeriesUpdateTells(true);

    // The page stores the start's own day, which the tool doesn't give: the
    // same dates. Read in the event's zone: there it is already the next day
    stored.setRecurrence(weekly(1, List.of(dayCode(NEXT_START))));
    updateRepetition("weekly", 1);
    verifySeriesUpdateTells(false);
    stored.setTimeZoneId(ZoneOffset.ofHours(18));
    stored.setRecurrence(weekly(1, List.of(dayCode(NEXT_START.plusDays(1)))));
    updateRepetition("weekly", 1);
    verifySeriesUpdateTells(false);
    // Another day than the start's, which the change keeps: the same dates
    stored.setTimeZoneId(null);
    stored.setRecurrence(weekly(1, List.of(dayCode(NEXT_START.plusDays(1)))));
    updateRepetition("weekly", 1);
    verifySeriesUpdateTells(false);

    // The same for a month's day
    stored.setRecurrence(monthly(NEXT_START.getDayOfMonth()));
    updateRepetition("monthly", 1);
    verifySeriesUpdateTells(false);
    stored.setRecurrence(monthly(NEXT_START.getDayOfMonth() == 1 ? 2 : 1));
    updateRepetition("monthly", 1);
    verifySeriesUpdateTells(false);

    // Every Monday and Wednesday stays so, and becomes every day once told
    stored.setRecurrence(weekly(1, List.of("MO", "WE")));
    updateRepetition("weekly", 1);
    verifySeriesUpdateTells(false);
    updateRepetition("daily", 1);
    verifySeriesUpdateTells(true);

    stored.setRecurrence(null);
    updateRepetition("weekly", 1);
    verifySeriesUpdateTells(true);
  }

  /** A frequency given again keeps what the call leaves out; another one is a new repetition. */
  @Test
  void updateAgendaEventKeepsWhatIsNotGivenOfARepetition() throws Exception {
    Event stored = stubStoredEventWith(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    LocalDate lastDay = NEXT_START.plusDays(90).toLocalDate();

    assertRepetitionSaved(stored, "weekly", null, null, null, 2, 8, null, true);
    // What some models send for an argument they leave out
    assertRepetitionSaved(stored, "WEEKLY", 0, "", 0, 2, 8, null, true);
    assertRepetitionSaved(stored, "weekly", 3, null, null, 3, 8, null, true);
    assertRepetitionSaved(stored, "weekly", null, null, 5, 2, 5, null, true);
    assertRepetitionSaved(stored, "weekly", null, lastDay.toString(), null, 2, 0, lastDay, true);
    assertRepetitionSaved(stored, "weekly", null, null, -1, 2, 0, null, true);
    // A last day given instead of a number of dates
    assertRepetitionSaved(stored, "weekly", null, lastDay.toString(), -1, 2, 0, lastDay, true);
    assertRepetitionSaved(stored, "weekly", null, lastDay.toString(), 5, 2, 5, null, true);

    assertRepetitionSaved(stored, "daily", null, null, null, 1, 0, null, false);
    assertRepetitionSaved(stored, "daily", null, null, 4, 1, 4, null, false);
  }

  /**
   * Changes the repetition of a series on Mondays and Wednesdays, every two
   * weeks, 8 times, and asserts the one saved.
   */
  private void assertRepetitionSaved(Event stored, // NOSONAR what is given, then what is expected
                                     String frequency,
                                     Integer interval,
                                     String until,
                                     Integer count,
                                     int savedInterval,
                                     int savedCount,
                                     LocalDate savedUntil,
                                     boolean daysKept) throws Exception {
    stored.setRecurrence(weekly(2, List.of("MO", "WE")));
    stored.getRecurrence().setCount(8);
    Mockito.clearInvocations(agendaEventService);
    tool.updateAgendaEvent(EVENT_ID, null, null, null, null, null, frequency, interval, until, count, null, null);
    verifySeriesUpdateTells(!(daysKept && savedInterval == 2 && savedCount == 8));
    EventRecurrence saved = stored.getRecurrence();
    assertEquals(savedInterval, saved.getInterval());
    assertEquals(savedCount, saved.getCount());
    assertEquals(savedUntil, saved.getUntil());
    assertEquals(daysKept ? List.of("MO", "WE") : null, saved.getByDay());
  }

  /**
   * A series over gets one more date when its first one moves a day earlier:
   * the invited people are told, whether it stores its day or not.
   */
  @Test
  void updateAgendaEventTellsOfAFinishedSeriesThatGetsADateToCome() throws Exception {
    Event stored = stubStoredEventWith(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    ZonedDateTime tomorrow = ZonedDateTime.now(ZoneOffset.UTC).plusDays(1).withHour(12).withMinute(0).withSecond(0).withNano(0);
    ZonedDateTime start = tomorrow.minusDays(27);
    for (List<String> days : Arrays.asList(null, List.of(dayCode(start)))) {
      stored.setStart(start);
      stored.setEnd(start.plusHours(1));
      stored.setTimeZoneId(ZoneOffset.UTC);
      stored.setRecurrence(weekly(1, days));
      stored.getRecurrence().setUntil(tomorrow.toLocalDate());
      stored.getRecurrence().setOverallEnd(tomorrow.minusDays(6).plusHours(1));
      // Three days earlier, its last date was yesterday
      assertMoveTells(false, start.minusDays(3));
      stored.setStart(start);
      stored.setEnd(start.plusHours(1));
      stored.setRecurrence(weekly(1, days));
      stored.getRecurrence().setUntil(tomorrow.toLocalDate());
      stored.getRecurrence().setOverallEnd(tomorrow.minusDays(6).plusHours(1));
      assertMoveTells(true, start.minusDays(1));
    }
  }

  /**
   * @param told whether the invited people are told
   * @param newStart the first date given to the stored series, for one hour
   */
  private void assertMoveTells(boolean told, ZonedDateTime newStart) throws Exception {
    Mockito.clearInvocations(agendaEventService);
    tool.updateAgendaEvent(EVENT_ID, null, null, null, rfc(newStart), rfc(newStart.plusHours(1)), null, null, null, null, null, null);
    Object[] tellInvited = Mockito.mockingDetails(agendaEventService)
                                  .getInvocations()
                                  .stream()
                                  .filter(call -> call.getMethod().getName().startsWith("updateEvent"))
                                  .map(call -> call.getArgument(call.getArguments().length - 2))
                                  .toArray();
    assertArrayEquals(new Object[] { told }, tellInvited);
  }

  /** One cancelled date is told as cancelled, once, and to somebody only. */
  @Test
  void cancelSingleOccurrenceTellsItIsCancelled() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    Event date = buildEvent(99L, CALENDAR_ID, NEXT_START, NEXT_END, EventStatus.CONFIRMED);
    date.setModifierId(OTHER_IDENTITY_ID);
    when(agendaEventService.saveEventExceptionalOccurrence(eq(EVENT_ID), any())).thenReturn(date);
    stubSeriesDate(NEXT_START);
    List<EventAttendee> invited = List.of(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    when(agendaEventAttendeeService.getEventAttendees(99L)).thenReturn(new EventAttendeeList(invited));

    tool.cancelAgendaEvent(EVENT_ID, rfc(NEXT_START));

    verify(agendaEventAttendeeService, times(1)).sendInvitations(eq(date),
                                                                 eq(invited),
                                                                 argThat(m -> m.hasModification(AgendaEventModificationType.DELETED)
                                                                              && m.getModifierId() == USER_IDENTITY_ID));
    // The messages read who cancelled on the event, not on the modification
    assertEquals(USER_IDENTITY_ID, date.getModifierId());

    Mockito.clearInvocations(agendaEventAttendeeService);
    date.setStatus(EventStatus.CANCELLED);
    tool.cancelAgendaEvent(EVENT_ID, rfc(NEXT_START));
    date.setStatus(EventStatus.CONFIRMED);
    when(agendaEventAttendeeService.getEventAttendees(99L)).thenReturn(new EventAttendeeList(List.of(attendee(USER_IDENTITY_ID))));
    tool.cancelAgendaEvent(EVENT_ID, rfc(NEXT_START));
    // A date already over
    when(agendaEventAttendeeService.getEventAttendees(99L)).thenReturn(new EventAttendeeList(invited));
    date.setStart(START);
    date.setEnd(END);
    tool.cancelAgendaEvent(EVENT_ID, rfc(NEXT_START));

    verify(agendaEventAttendeeService, never()).sendInvitations(any(), any(), any());
  }

  /** A day the series doesn't have is refused, and nothing is written. */
  @Test
  void cancelSingleOccurrenceRefusesADayTheSeriesDoesNotHave() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSeriesDate(NEXT_START);
    when(agendaEventService.getEventOccurrence(eq(EVENT_ID), any(), any(), eq(USER_IDENTITY_ID))).thenReturn(null);
    String day = rfc(NEXT_START);
    assertThrows(IllegalArgumentException.class, () -> tool.cancelAgendaEvent(EVENT_ID, day));

    Event series = stubSeriesDate(NEXT_START);
    // A weekly one, found by its UTC day: in Auckland it is on the next day
    series.setTimeZoneId(ZoneOffset.ofHours(13));
    String dayBefore = rfc(NEXT_START.withHour(1));
    Event evening = buildEvent(0L, CALENDAR_ID, NEXT_START.withHour(20), NEXT_END.withHour(21), EventStatus.CONFIRMED);
    evening.setOccurrence(new EventOccurrence(NEXT_START.withHour(20), false, false));
    when(agendaEventService.getEventOccurrence(eq(EVENT_ID), any(), any(), eq(USER_IDENTITY_ID))).thenReturn(evening);
    assertThrows(IllegalArgumentException.class, () -> tool.cancelAgendaEvent(EVENT_ID, dayBefore));

    // An hourly series: the service answers another date of the same day
    series = stubSeriesDate(NEXT_START);
    series.getRecurrence().setFrequency(EventRecurrenceFrequency.HOURLY);
    String halfPast = rfc(NEXT_START.plusMinutes(30));
    assertThrows(IllegalArgumentException.class, () -> tool.cancelAgendaEvent(EVENT_ID, halfPast));

    verify(agendaEventService, never()).saveEventExceptionalOccurrence(anyLong(), any());
  }

  /** An event over before and after its change is told to nobody. */
  @Test
  void updateAgendaEventTellsNobodyOfAnEventAlreadyOver() throws Exception {
    Event stored = stubStoredEventWith(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    stored.setStart(START);
    stored.setEnd(END);
    updateAndVerifyTold(false, "Another room", null, null, false);
    updateAndVerifyTold(false, null, rfc(START.plusHours(1)), rfc(END.plusHours(1)), false);
    // Moved from the past to the future, then from the future to the past
    updateAndVerifyTold(true, null, rfc(NEXT_START), rfc(NEXT_END), false);
    stored.setStart(NEXT_START);
    stored.setEnd(NEXT_END);
    updateAndVerifyTold(true, null, rfc(START), rfc(END), false);

    // A series that began in the past is over after its last date only
    stored.setStart(START);
    stored.setEnd(END);
    stored.setRecurrence(weekly(1, null));
    updateAndVerifyTold(true, "Another room", null, null, true);
    stored.getRecurrence().setOverallEnd(NEXT_END);
    updateAndVerifyTold(true, "Another room", null, null, true);
    stored.getRecurrence().setOverallEnd(END.plusDays(7));
    updateAndVerifyTold(false, "Another room", null, null, true);

    // The same series given a repetition: over when its last date is
    assertRepetitionTells(false, stored, "Another room", null, null);
    assertRepetitionTells(false, stored, null, START.plusDays(14), null);
    assertRepetitionTells(true, stored, null, NEXT_START, null);
    assertRepetitionTells(false, stored, null, null, 3);
    assertRepetitionTells(true, stored, null, null, 500);
    stored.getRecurrence().setCount(3);
    assertRepetitionTells(false, stored, "Another room", null, 3);
    stored.getRecurrence().setCount(0);
    stored.getRecurrence().setInterval(2);
    assertRepetitionTells(true, stored, null, null, null);
  }

  /** A series whose last date was postponed on its own isn't over yet. */
  @Test
  void updateAgendaEventTellsOfASeriesWithAPostponedDate() throws Exception {
    Event stored = stubStoredEventWith(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    stored.setStart(START);
    stored.setEnd(END);
    stored.setRecurrence(weekly(1, null));
    stored.getRecurrence().setOverallEnd(END.plusDays(7));
    Event postponed = buildEvent(99L, CALENDAR_ID, NEXT_START, NEXT_END, EventStatus.CONFIRMED);
    when(agendaEventService.getExceptionalOccurrenceEvents(eq(EVENT_ID), any(), eq(USER_IDENTITY_ID))).thenReturn(List.of(postponed));
    updateAndVerifyTold(true, "Another room", null, null, true);

    postponed.setStatus(EventStatus.CANCELLED);
    updateAndVerifyTold(false, "Another room", null, null, true);
    postponed.setStatus(EventStatus.CONFIRMED);
    postponed.setEnd(END.plusDays(8));
    updateAndVerifyTold(false, "Another room", null, null, true);
  }

  /**
   * The end stored for a number of hours can be too early, on a series saved
   * before EXO-98660 or repeated with a filter: the series is over after its last
   * date.
   */
  @Test
  void updateAgendaEventTellsOfAnHourlySeriesStillRunning() throws Exception {
    Event stored = stubStoredEventWith(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).minusHours(3).withNano(0);
    stored.setStart(start);
    stored.setEnd(start.plusMinutes(30));
    stored.setTimeZoneId(ZoneOffset.UTC);
    stored.setRecurrence(weekly(1, null));
    stored.getRecurrence().setFrequency(EventRecurrenceFrequency.HOURLY);
    stored.getRecurrence().setOverallEnd(start.plusMinutes(30));
    stored.getRecurrence().setCount(8);
    updateAndVerifyTold(true, "Another room", null, null, true);
    stored.getRecurrence().setCount(2);
    updateAndVerifyTold(false, "Another room", null, null, true);
  }

  /** A rare repetition whose next date is more than five years away isn't over; one that has none left is. */
  @Test
  void updateAgendaEventTellsOfARareRepetition() throws Exception {
    Event stored = stubStoredEventWith(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    ZonedDateTime start = ZonedDateTime.now(ZoneOffset.UTC).minusYears(4).withNano(0);
    stored.setStart(start);
    stored.setEnd(start.plusHours(1));
    stored.setTimeZoneId(ZoneOffset.UTC);
    tool.updateAgendaEvent(EVENT_ID, null, null, null, null, null, "yearly", 10, null, 3, null, null);
    verifySeriesUpdateTells(true);
    Mockito.clearInvocations(agendaEventService);
    stored.setRecurrence(null);
    tool.updateAgendaEvent(EVENT_ID, null, null, null, null, null, "yearly", 1, null, 3, null, null);
    verifySeriesUpdateTells(false);
  }

  /** A repetition that begins years from now is to come, however far. */
  @Test
  void updateAgendaEventTellsOfARepetitionFarAhead() throws Exception {
    Event stored = stubStoredEventWith(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    stored.setStart(START);
    stored.setEnd(END);
    ZonedDateTime far = NEXT_START.plusYears(6);
    tool.updateAgendaEvent(EVENT_ID, null, null, null, rfc(far), rfc(far.plusHours(1)), "weekly", 1, null, 5, null, null);
    verifySeriesUpdateTells(true);
  }

  /**
   * A stored date of a series doesn't repeat: a repetition given with its new
   * title is dropped by the service, and tells nobody.
   */
  @Test
  void updateAgendaEventIgnoresARepetitionGivenForOneDate() throws Exception {
    Event date = stubStoredEventWith(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    date.setOccurrence(new EventOccurrence(NEXT_START, true, false));
    Mockito.clearInvocations(agendaEventService);
    tool.updateAgendaEvent(EVENT_ID, "New title", null, null, null, null, "weekly", 1, null, null, null, null);
    verifySeriesUpdateTells(false);
  }

  /**
   * A date poll isn't moved, since every vote would be lost: not even with a
   * new repetition. Its place changes, and is told.
   */
  @Test
  void updateAgendaEventRefusesToMoveADatePoll() throws Exception {
    Event poll = stubStoredEventWith(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    poll.setStatus(EventStatus.TENTATIVE);
    String later = rfc(NEXT_START.plusHours(2));
    String laterEnd = rfc(NEXT_END.plusHours(2));
    assertThrows(IllegalArgumentException.class,
                 () -> tool.updateAgendaEvent(EVENT_ID, null, null, null, later, null, null, null, null, null, null, null));
    assertThrows(IllegalArgumentException.class,
                 () -> tool.updateAgendaEvent(EVENT_ID, null, null, null, null, laterEnd, null, null, null, null, null, null));
    assertThrows(IllegalArgumentException.class,
                 () -> tool.updateAgendaEvent(EVENT_ID, null, null, null, later, laterEnd, "weekly", 1, null, null, null, null));
    verify(agendaEventService, never()).updateEventFields(anyLong(), any(), anyBoolean(), anyBoolean(), anyLong());
    verify(agendaEventService, never()).updateEvent(any(), any(), any(), any(), any(), any(), anyBoolean(), anyLong());

    updateAndVerifyTold(true, "Another room", rfc(NEXT_START), rfc(NEXT_END), false);
  }

  /**
   * An all-day event takes the day as written, whatever its offset, with a
   * repetition as without one: the comparison and the save agree.
   */
  @Test
  void updateAgendaEventReadsTheDayOfAnAllDaySeriesAsWritten() throws Exception {
    Event stored = stubStoredEventWith(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    ZonedDateTime day = NEXT_START.toLocalDate().atStartOfDay(ZoneOffset.UTC);
    stored.setAllDay(true);
    stored.setStart(day);
    stored.setEnd(day.plusDays(1).minusSeconds(1));
    stored.setRecurrence(weekly(1, null));
    Mockito.clearInvocations(agendaEventService);

    String sameDay = rfc(day.withZoneSameLocal(ZoneOffset.ofHours(1)));
    tool.updateAgendaEvent(EVENT_ID, null, null, null, sameDay, sameDay, "weekly", 1, null, null, null, null);

    verifySeriesUpdateTells(false);
    assertEquals(day, stored.getStart());
    assertEquals(day.plusDays(1).minusSeconds(1), stored.getEnd());

    // The bounds the tools return, in the offset of a user east then west of
    // UTC, where they write the day after or the day before
    for (int offset : List.of(1, -5)) {
      String start = rfc(day.withZoneSameInstant(ZoneOffset.ofHours(offset)));
      String end = rfc(day.plusDays(1).minusSeconds(1).withZoneSameInstant(ZoneOffset.ofHours(offset)));
      Mockito.clearInvocations(agendaEventService);
      tool.updateAgendaEvent(EVENT_ID, null, null, null, start, end, "weekly", 1, null, null, null, null);
      verifySeriesUpdateTells(false);
      assertEquals(day, stored.getStart());
      assertEquals(day.plusDays(1).minusSeconds(1), stored.getEnd());

      stored.setRecurrence(null);
      Mockito.clearInvocations(agendaEventService);
      tool.updateAgendaEvent(EVENT_ID, null, null, null, start, end, null, null, null, null, null, null);
      verify(agendaEventService).updateEventFields(eq(EVENT_ID),
                                                   argThat(f -> f.get("start").get(0).startsWith(day.toLocalDate().toString())
                                                                && f.get("end").get(0).startsWith(day.toLocalDate().toString())),
                                                   eq(false),
                                                   eq(false),
                                                   eq(USER_IDENTITY_ID));
      stored.setRecurrence(weekly(1, null));
    }
  }

  /** An all-day event of yesterday moved to today isn't over: it is told. */
  @Test
  void updateAgendaEventTellsOfAnAllDayEventMovedToToday() throws Exception {
    Event stored = stubStoredEventWith(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    ZonedDateTime today = ZonedDateTime.now(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC);
    stored.setAllDay(true);
    stored.setStart(today.minusDays(1));
    stored.setEnd(today.minusSeconds(1));

    updateAndVerifyTold(true, null, rfc(today), rfc(today), false);
    updateAndVerifyTold(false, null, rfc(today.minusDays(2)), rfc(today.minusDays(2)), false);
  }

  /** A blank start is the service's to refuse. */
  @Test
  void updateAgendaEventLeavesABlankStartToTheService() throws Exception {
    stubStoredEventWith(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    updateAndVerifyTold(false, null, "", null, false);
  }

  /**
   * Asserts whether an update tells the invited people.
   *
   * @param told expected answer
   * @param summary title given, or null
   * @param location place given, or null
   * @param start start given, or null
   * @param end end given, or null
   */
  private void assertUpdateTells(boolean told, String summary, String location, String start, String end) throws Exception {
    stubStoredEventWith(attendee(USER_IDENTITY_ID), attendee(OTHER_IDENTITY_ID));
    Mockito.clearInvocations(agendaEventService);

    tool.updateAgendaEvent(EVENT_ID, summary, null, location, start, end, null, null, null, null, null, null);

    verify(agendaEventService, times(1)).updateEventFields(eq(EVENT_ID), any(), eq(false), eq(told), eq(USER_IDENTITY_ID));
  }

  /**
   * @param attendees who is invited to the stored event
   * @return the stored event, in the place « Room »
   */
  private Event stubStoredEventWith(EventAttendee... attendees) throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event stored = buildEvent(EVENT_ID, CALENDAR_ID, NEXT_START, NEXT_END, EventStatus.CONFIRMED);
    stored.setLocation("Room");
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(stored);
    when(agendaEventAttendeeService.getEventAttendees(EVENT_ID)).thenReturn(new EventAttendeeList(List.of(attendees)));
    return stored;
  }

  /**
   * Updates the stored event and asserts how the service is asked to do it.
   *
   * @param told whether the invited people are told
   * @param location place given, or null
   * @param start start given, or null
   * @param end end given, or null
   * @param everyDate whether the dates a series stores follow
   */
  private void updateAndVerifyTold(boolean told, String location, String start, String end, boolean everyDate) throws Exception {
    Mockito.clearInvocations(agendaEventService);
    tool.updateAgendaEvent(EVENT_ID, null, null, location, start, end, null, null, null, null, null, null);
    verify(agendaEventService, times(1)).updateEventFields(eq(EVENT_ID), any(), eq(everyDate), eq(told), eq(USER_IDENTITY_ID));
  }

  /**
   * @param start start of the one date the service finds, whatever is asked
   * @return the weekly series it belongs to
   */
  private Event stubSeriesDate(ZonedDateTime start) throws Exception {
    Event series = buildEvent(EVENT_ID, CALENDAR_ID, start, start.plusHours(1), EventStatus.CONFIRMED);
    series.setRecurrence(weekly(1, null));
    when(agendaEventService.getEventById(eq(EVENT_ID), any(), eq(USER_IDENTITY_ID))).thenReturn(series);
    Event date = buildEvent(0L, CALENDAR_ID, start, start.plusHours(1), EventStatus.CONFIRMED);
    date.setOccurrence(new EventOccurrence(start, false, false));
    when(agendaEventService.getEventOccurrence(eq(EVENT_ID), any(), any(), eq(USER_IDENTITY_ID))).thenReturn(date);
    return series;
  }

  /**
   * Gives a weekly repetition to a series already over, asserts whether it is
   * told, and puts the series back.
   *
   * @param told whether the invited people are told
   * @param stored the series
   * @param location place given, or null
   * @param until day its repetition ends on, or null
   * @param count number of its dates, or null
   */
  private void assertRepetitionTells(boolean told, Event stored, String location, ZonedDateTime until, Integer count) throws Exception {
    EventRecurrence recurrence = stored.getRecurrence();
    Mockito.clearInvocations(agendaEventService);
    tool.updateAgendaEvent(EVENT_ID, null, null, location, null, null, "weekly", 1, until == null ? null : rfc(until), count, null, null);
    verifySeriesUpdateTells(told);
    stored.setRecurrence(recurrence);
    stored.setLocation("Room");
  }

  private String dayCode(ZonedDateTime date) {
    return date.getDayOfWeek().name().substring(0, 2);
  }

  private EventRecurrence monthly(int day) {
    EventRecurrence recurrence = weekly(1, null);
    recurrence.setFrequency(EventRecurrenceFrequency.MONTHLY);
    recurrence.setByMonthDay(List.of(String.valueOf(day)));
    return recurrence;
  }

  private String rfc(ZonedDateTime date) {
    return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(date);
  }

  private EventAttendee attendee(long identityId) {
    return new EventAttendee(0, identityId, EventAttendeeResponse.NEEDS_ACTION);
  }

  private EventRecurrence weekly(int interval, List<String> days) {
    EventRecurrence recurrence = new EventRecurrence();
    recurrence.setFrequency(EventRecurrenceFrequency.WEEKLY);
    recurrence.setInterval(interval);
    recurrence.setByDay(days);
    return recurrence;
  }

  private void updateRepetition(String frequency, int interval) throws Exception {
    Mockito.clearInvocations(agendaEventService);
    tool.updateAgendaEvent(EVENT_ID, null, null, null, null, null, frequency, interval, null, null, null, null);
  }

  private void verifySeriesUpdateTells(boolean told) throws Exception {
    verify(agendaEventService, times(1)).updateEvent(any(), any(), any(), any(), any(), any(), eq(told), eq(USER_IDENTITY_ID));
  }

  @Test
  void updateAgendaEventNotFoundFails() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(null);
    assertThrows(ObjectNotFoundException.class,
                 () -> tool.updateAgendaEvent(EVENT_ID, "x", null, null, null, null, null, null, null, null, null, null));
  }

  @Test
  void updateAgendaEventWithRecurrenceUntilSucceeds() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event existing = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(existing);
    when(agendaEventService.updateEvent(any(), any(), any(), any(), any(), any(), anyBoolean(), eq(USER_IDENTITY_ID)))
                                                                                                                     .thenReturn(existing);

    AgendaEventModel model = tool.updateAgendaEvent(EVENT_ID,
                                                    "Weekly sync",
                                                    "desc",
                                                    "room",
                                                    null,
                                                    null,
                                                    "weekly",
                                                    null,
                                                    "2026-09-01T00:00:00Z",
                                                    null,
                                                    null, null);

    assertNotNull(model);
    verify(agendaEventService,
          times(1)).updateEvent(argThat(e -> e.getRecurrence() != null
                                             && e.getRecurrence().getFrequency() == EventRecurrenceFrequency.WEEKLY
                                             && e.getRecurrence().getUntil() != null),
                                any(),
                                any(),
                                any(),
                                any(),
                                any(),
                                eq(false),
                                eq(USER_IDENTITY_ID));
    verify(agendaEventService, never()).updateEventFields(anyLong(), any(), anyBoolean(), anyBoolean(), anyLong());
  }

  // --- invite_users / invite_space happy paths --------------------------------

  @Test
  void inviteUsersToAgendaEventSucceeds() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    when(agendaEventAttendeeService.getEventAttendees(EVENT_ID)).thenReturn(new EventAttendeeList(Collections.emptyList()));
    Identity johnIdentity = Mockito.mock(Identity.class);
    when(johnIdentity.getIdentityId()).thenReturn(300L);
    when(identityManager.getOrCreateUserIdentity("john")).thenReturn(johnIdentity);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event fetched = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(fetched);

    AgendaEventModel model = tool.inviteUsersToAgendaEvent(EVENT_ID, List.of("john"));

    assertNotNull(model);
    verify(agendaEventAttendeeService,
          times(1)).saveEventAttendees(any(), any(), eq(USER_IDENTITY_ID), eq(false), eq(false), any());
  }

  @Test
  void inviteSpaceToAgendaEventSucceeds() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(SPACE_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    when(agendaEventAttendeeService.getEventAttendees(EVENT_ID)).thenReturn(new EventAttendeeList(Collections.emptyList()));
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event fetched = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(fetched);

    AgendaEventModel model = tool.inviteSpaceToAgendaEvent(EVENT_ID, SPACE_ID);

    assertNotNull(model);
    verify(agendaEventAttendeeService,
          times(1)).saveEventAttendees(any(), any(), eq(USER_IDENTITY_ID), eq(false), eq(false), any());
  }

  // --- invitations under a space scope -----------------------------------------

  /**
   * In a call limited to a space, users are invited to an event only when
   * they are members of that space, and nobody is when the call's identity
   * can't be read. A call that isn't limited invites anyone the event's
   * access rules allow, as before.
   * Mutants: the membership check removed, negated, run on an unlimited
   * call, or an unreadable identity taken as unlimited.
   *
   * @throws Exception never
   */
  @Test
  void invitedUsersOfACallLimitedToASpaceAreMembersOfIt() throws Exception {
    stubInvitableEvent();
    org.exoplatform.social.core.space.model.Space scope = Mockito.mock(org.exoplatform.social.core.space.model.Space.class);
    when(spaceService.getSpaceById(12L)).thenReturn(scope);
    when(spaceService.isMember(scope, "john")).thenReturn(false);

    scopeSpaceId = 12L;
    assertThrows(IllegalAccessException.class, () -> tool.inviteUsersToAgendaEvent(EVENT_ID, List.of("john")));
    scopeSpaceId = null;
    scopeUnreadable = true;
    assertThrows(IllegalAccessException.class, () -> tool.inviteUsersToAgendaEvent(EVENT_ID, List.of("john")));
    verify(agendaEventAttendeeService, never()).saveEventAttendees(any(), any(), anyLong(), anyBoolean(), anyBoolean(), any());

    scopeUnreadable = false;
    scopeSpaceId = 12L;
    when(spaceService.isMember(scope, "john")).thenReturn(true);
    tool.inviteUsersToAgendaEvent(EVENT_ID, List.of("john"));
    scopeSpaceId = null;
    when(spaceService.isMember(scope, "john")).thenReturn(false);
    tool.inviteUsersToAgendaEvent(EVENT_ID, List.of("john"));
    verify(agendaEventAttendeeService, times(2)).saveEventAttendees(any(), any(), anyLong(), anyBoolean(), anyBoolean(), any());
  }

  /**
   * Inviting users sends the invitation, as an added event, naming every
   * attendee and leaving out of its recipients the users already invited,
   * who stay attendees but are not notified again; inviting only users
   * already invited sends nothing.
   * Mutants: no invitation sent, the existing attendees left out of it or
   * not left out of its recipients, or sent when nobody new is invited.
   *
   * @throws Exception never
   */
  @Test
  @SuppressWarnings("unchecked")
  void theInvitationGoesToTheNewlyInvitedUsersOnly() throws Exception {
    Event event = stubInvitableEvent();
    Identity maryIdentity = Mockito.mock(Identity.class);
    when(maryIdentity.isUser()).thenReturn(true);
    when(maryIdentity.getRemoteId()).thenReturn("mary");
    when(identityManager.getIdentity(301L)).thenReturn(maryIdentity);
    EventAttendee mary = new EventAttendee(1L, 301L, EventAttendeeResponse.ACCEPTED);
    when(agendaEventAttendeeService.getEventAttendees(EVENT_ID)).thenReturn(new EventAttendeeList(List.of(mary)));

    tool.inviteUsersToAgendaEvent(EVENT_ID, List.of("mary", "john"));

    ArgumentCaptor<List<EventAttendee>> saved = ArgumentCaptor.forClass(List.class);
    verify(agendaEventAttendeeService).saveEventAttendees(eq(event), saved.capture(), eq(USER_IDENTITY_ID), eq(false), eq(false), any());
    assertEquals(Set.of(300L, 301L), saved.getValue().stream().map(EventAttendee::getIdentityId).collect(Collectors.toSet()));
    ArgumentCaptor<List<EventAttendee>> notified = ArgumentCaptor.forClass(List.class);
    ArgumentCaptor<AgendaEventModification> modification = ArgumentCaptor.forClass(AgendaEventModification.class);
    ArgumentCaptor<Set<String>> alreadyInvited = ArgumentCaptor.forClass(Set.class);
    verify(agendaEventAttendeeService).sendInvitations(eq(event), notified.capture(), alreadyInvited.capture(), modification.capture());
    assertEquals(Set.of(300L, 301L), notified.getValue().stream().map(EventAttendee::getIdentityId).collect(Collectors.toSet()));
    assertEquals(Set.of("mary"), alreadyInvited.getValue());
    assertTrue(modification.getValue().hasModification(AgendaEventModificationType.ADDED));
    assertEquals(USER_IDENTITY_ID, modification.getValue().getModifierId());

    tool.inviteUsersToAgendaEvent(EVENT_ID, List.of("mary"));
    verify(agendaEventAttendeeService, times(1)).sendInvitations(any(), any(), any(), any());
  }

  /**
   * In a call limited to a space, only that space can be invited to an
   * event, and none when the call's identity can't be read; the invitation
   * goes to the invited space, and inviting a space already invited sends
   * nothing. A call that isn't limited invites any space the user can access.
   * Mutants: the space check removed or negated, an unreadable identity taken
   * as unlimited, or the invitation not sent.
   *
   * @throws Exception never
   */
  @Test
  @SuppressWarnings("unchecked")
  void aCallLimitedToASpaceInvitesThatSpaceOnly() throws Exception {
    Event event = stubInvitableEvent();
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(SPACE_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);

    scopeSpaceId = 12L;
    assertThrows(IllegalAccessException.class, () -> tool.inviteSpaceToAgendaEvent(EVENT_ID, SPACE_ID));
    scopeSpaceId = null;
    scopeUnreadable = true;
    assertThrows(IllegalAccessException.class, () -> tool.inviteSpaceToAgendaEvent(EVENT_ID, SPACE_ID));
    verify(agendaEventAttendeeService, never()).saveEventAttendees(any(), any(), anyLong(), anyBoolean(), anyBoolean(), any());

    scopeUnreadable = false;
    scopeSpaceId = SPACE_ID;
    tool.inviteSpaceToAgendaEvent(EVENT_ID, SPACE_ID);
    ArgumentCaptor<List<EventAttendee>> notified = ArgumentCaptor.forClass(List.class);
    verify(agendaEventAttendeeService).sendInvitations(eq(event), notified.capture(), any(), any());
    assertEquals(List.of(OWNER_IDENTITY_ID), notified.getValue().stream().map(EventAttendee::getIdentityId).toList());

    scopeSpaceId = null;
    tool.inviteSpaceToAgendaEvent(EVENT_ID, SPACE_ID);
    verify(agendaEventAttendeeService, times(2)).saveEventAttendees(any(), any(), anyLong(), anyBoolean(), anyBoolean(), any());

    Identity spaceIdentity = identityManager.getOrCreateSpaceIdentity(SPACE_PRETTY_NAME);
    when(spaceIdentity.isSpace()).thenReturn(true);
    org.exoplatform.social.core.space.model.Space space = new org.exoplatform.social.core.space.model.Space();
    space.setId(String.valueOf(SPACE_ID));
    space.setPrettyName(SPACE_PRETTY_NAME);
    space.setDisplayName(SPACE_PRETTY_NAME);
    space.setVisibility("private");
    space.setRegistration("validation");
    space.setMembers(new String[0]);
    space.setManagers(new String[0]);
    when(spaceService.getSpaceById(SPACE_ID)).thenReturn(space);
    when(spaceService.getSpaceByPrettyName(SPACE_PRETTY_NAME)).thenReturn(space);
    when(identityManager.getIdentity(OWNER_IDENTITY_ID)).thenReturn(spaceIdentity);
    EventAttendee invitedSpace = new EventAttendee(2L, OWNER_IDENTITY_ID, EventAttendeeResponse.NEEDS_ACTION);
    when(agendaEventAttendeeService.getEventAttendees(EVENT_ID)).thenReturn(new EventAttendeeList(List.of(invitedSpace)));
    tool.inviteSpaceToAgendaEvent(EVENT_ID, SPACE_ID);
    verify(agendaEventAttendeeService, times(2)).sendInvitations(any(), any(), any(), any());
  }

  /**
   * A date poll confirmed in a call limited to a space returns no conflicts
   * report, which reads the attendees' own agendas; one confirmed in a call
   * that isn't limited returns it, and so does none when the identity can't
   * be read, which counts as limited.
   * Mutants: the report kept under a scope, or dropped everywhere.
   *
   * @throws Exception never
   */
  @Test
  void aDatePollConfirmedInACallLimitedToASpaceReportsNoConflicts() throws Exception {
    EventDateOption option = new EventDateOption(10L, EVENT_ID, START, END, false, false, null);
    when(agendaEventDatePollService.getEventDateOption(eq(10L), eq(ZoneOffset.UTC))).thenReturn(option);
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event event = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(event);

    scopeSpaceId = 12L;
    assertNull(tool.confirmDatePoll(10L).getConflicts());
    scopeSpaceId = null;
    scopeUnreadable = true;
    assertNull(tool.confirmDatePoll(10L).getConflicts());
    scopeUnreadable = false;
    assertNotNull(tool.confirmDatePoll(10L).getConflicts());
    verify(agendaEventService, times(3)).selectEventDateOption(EVENT_ID, 10L, USER_IDENTITY_ID);
  }

  /**
   * The space a call is limited to is the one its acting identity carries;
   * an identity without a scope, or none, is unlimited, and one that can't be
   * read fails the read and counts as limited. Runs the real
   * {@code getScopeSpaceId} and {@code isSpaceScoped}, which the other tests
   * stub.
   * Mutants: the scope not read, or the read failure taken as unlimited.
   */
  @Test
  void theScopeSpaceIsTheOneTheActingIdentityCarries() {
    AgendaEventMcpTool realTool = new AgendaEventMcpTool(agendaCalendarService,
                                                         agendaEventService,
                                                         null,
                                                         null,
                                                         agendaEventConferenceService,
                                                         agendaEventAttendeeService,
                                                         agendaEventDatePollService,
                                                         agendaEventReminderService,
                                                         Mockito.mock(org.exoplatform.agenda.service.AgendaRemoteEventService.class),
                                                         agendaUserSettingsService,
                                                         portalConfigService,
                                                         profilePropertyService,
                                                         permanentLinkService,
                                                         translationService,
                                                         identityManager,
                                                         spaceService,
                                                         userAcl,
                                                         new AgendaMeetingZone(userTimeZoneService));
    ActingIdentity limited = Mockito.mock(ActingIdentity.class);
    when(limited.spaceScope()).thenReturn(7L);
    ActingIdentity unlimited = Mockito.mock(ActingIdentity.class);
    when(unlimited.spaceScope()).thenReturn(null);
    try (MockedStatic<McpToolUtils> mocked = Mockito.mockStatic(McpToolUtils.class)) {
      mocked.when(McpToolUtils::getCurrentActingIdentity).thenReturn(limited);
      assertEquals(Long.valueOf(7L), realTool.getScopeSpaceId());
      assertTrue(realTool.isSpaceScoped());
      mocked.when(McpToolUtils::getCurrentActingIdentity).thenReturn(unlimited);
      assertNull(realTool.getScopeSpaceId());
      assertFalse(realTool.isSpaceScoped());
      mocked.when(McpToolUtils::getCurrentActingIdentity).thenReturn(null);
      assertNull(realTool.getScopeSpaceId());
      mocked.when(McpToolUtils::getCurrentActingIdentity).thenThrow(new IllegalStateException("refused"));
      assertThrows(IllegalStateException.class, realTool::getScopeSpaceId);
      assertTrue(realTool.isSpaceScoped());
    }
  }

  /**
   * Inviting a space leaves out of its invitation the members who already
   * attend by name, and inviting a user by name leaves out of it a user who
   * already attends through an invited space or as a guest: the dispatch
   * names every user who already attends, by name, as a guest or as a member
   * of an invited space.
   * Mutants: the users attending by name, the guests, or the members of
   * invited spaces, left out of the already-invited users.
   *
   * @throws Exception never
   */
  @Test
  @SuppressWarnings("unchecked")
  void theInvitationLeavesOutEveryoneWhoAlreadyAttends() throws Exception {
    Event event = stubInvitableEvent();
    org.exoplatform.social.core.space.model.Space invitedSpace = spaceService.getSpaceById(SPACE_ID);
    when(invitedSpace.getId()).thenReturn(String.valueOf(SPACE_ID));
    when(invitedSpace.getVisibility()).thenReturn("private");
    when(invitedSpace.getRegistration()).thenReturn("validation");
    when(invitedSpace.getMembers()).thenReturn(new String[0]);
    when(invitedSpace.getManagers()).thenReturn(new String[0]);
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(SPACE_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    Identity maryIdentity = Mockito.mock(Identity.class);
    when(maryIdentity.isUser()).thenReturn(true);
    when(maryIdentity.getRemoteId()).thenReturn("mary");
    when(identityManager.getIdentity(301L)).thenReturn(maryIdentity);
    EventAttendee mary = new EventAttendee(1L, 301L, EventAttendeeResponse.ACCEPTED);
    when(agendaEventAttendeeService.getEventAttendees(EVENT_ID)).thenReturn(new EventAttendeeList(List.of(mary)));

    tool.inviteSpaceToAgendaEvent(EVENT_ID, SPACE_ID);

    ArgumentCaptor<Set<String>> alreadyInvited = ArgumentCaptor.forClass(Set.class);
    verify(agendaEventAttendeeService).sendInvitations(eq(event), any(), alreadyInvited.capture(), any());
    assertEquals(Set.of("mary"), alreadyInvited.getValue());

    Identity otherSpaceIdentity = Mockito.mock(Identity.class);
    when(otherSpaceIdentity.isSpace()).thenReturn(true);
    when(otherSpaceIdentity.getRemoteId()).thenReturn("legal");
    when(identityManager.getIdentity(302L)).thenReturn(otherSpaceIdentity);
    org.exoplatform.social.core.space.model.Space legal = new org.exoplatform.social.core.space.model.Space();
    legal.setPrettyName("legal");
    legal.setMembers(new String[] { "john", "paul" });
    legal.setManagers(new String[0]);
    legal.setVisibility("private");
    legal.setRegistration("validation");
    when(spaceService.getSpaceByPrettyName("legal")).thenReturn(legal);
    EventAttendee legalSpace = new EventAttendee(2L, 302L, EventAttendeeResponse.NEEDS_ACTION);
    Identity guestIdentity = Mockito.mock(Identity.class);
    when(guestIdentity.getProviderId()).thenReturn(org.exoplatform.agenda.plugin.AgendaGuestUserIdentityProvider.NAME);
    when(guestIdentity.getRemoteId()).thenReturn("guest@example.org");
    when(identityManager.getIdentity(303L)).thenReturn(guestIdentity);
    EventAttendee guest = new EventAttendee(3L, 303L, EventAttendeeResponse.NEEDS_ACTION);
    when(agendaEventAttendeeService.getEventAttendees(EVENT_ID)).thenReturn(new EventAttendeeList(List.of(legalSpace, guest)));

    tool.inviteUsersToAgendaEvent(EVENT_ID, List.of("john"));

    verify(agendaEventAttendeeService, times(2)).sendInvitations(eq(event), any(), alreadyInvited.capture(), any());
    assertEquals(Set.of("john", "paul", "guest@example.org"), alreadyInvited.getValue());
  }

  /**
   * An event updated in a call limited to a space returns no conflicts
   * report, which reads the attendees' own agendas, and neither does one
   * whose call identity can't be read, which counts as limited; one updated
   * in a call that isn't limited returns it.
   * Mutants: the report kept under a scope, or dropped everywhere.
   *
   * @throws Exception never
   */
  @Test
  void anEventUpdatedInACallLimitedToASpaceReportsNoConflicts() throws Exception {
    Event event = stubInvitableEvent();
    when(agendaEventService.getEventById(EVENT_ID)).thenReturn(event);

    scopeSpaceId = 12L;
    assertNull(tool.updateAgendaEvent(EVENT_ID, "Renewals", null, null, null, null, null, null, null, null, false, null).getConflicts());
    scopeSpaceId = null;
    scopeUnreadable = true;
    assertNull(tool.updateAgendaEvent(EVENT_ID, "Renewals", null, null, null, null, null, null, null, null, false, null).getConflicts());
    scopeUnreadable = false;
    assertNotNull(tool.updateAgendaEvent(EVENT_ID, "Renewals", null, null, null, null, null, null, null, null, false, null).getConflicts());
  }

  /**
   * A space event created in a call limited to a space returns no conflicts
   * report, which reads the caller's busy times in their own agendas, and
   * neither does one whose call identity can't be read, which counts as
   * limited; one created in a call that isn't limited returns the caller's
   * busy slot.
   * Mutants: the report kept under a scope, or dropped everywhere.
   *
   * @throws Exception never
   */
  @Test
  void aSpaceEventCreatedInACallLimitedToASpaceReportsNoConflicts() throws Exception {
    when(userAcl.hasPermission(any(),
                               eq(String.valueOf(SPACE_ID)),
                               any(),
                               any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    when(currentUserIdentityMock.getRemoteId()).thenReturn(USERNAME);
    Event busyEvent = buildEvent(700L, 900L, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(List.of(busyEvent));
    Event created = buildEvent(600L, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.createEvent(any(), any(), any(), any(), any(), any(), anyBoolean(), eq(USER_IDENTITY_ID)))
                                                                                                                     .thenReturn(created);

    scopeSpaceId = SPACE_ID;
    assertNull(createSpaceEvent().getConflicts());
    scopeSpaceId = null;
    scopeUnreadable = true;
    assertNull(createSpaceEvent().getConflicts());
    scopeUnreadable = false;
    ConflictsModel conflicts = createSpaceEvent().getConflicts();
    assertNotNull(conflicts);
    assertEquals(1, conflicts.getConflicts().size());
  }

  private AgendaEventModel createSpaceEvent() throws Exception {
    return tool.createAgendaEvent(SPACE_ID,
                                  "Kickoff",
                                  null,
                                  null,
                                  "2026-07-20T09:00:00Z",
                                  "2026-07-20T10:00:00Z",
                                  null,
                                  null,
                                  null,
                                  null,
                                  null,
                                  false,
                                  null);
  }

  /**
   * @return an event of the space calendar that the current user may edit,
   *         with no attendee yet, where john can be invited
   * @throws Exception never, the services are mocks
   */
  private Event stubInvitableEvent() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    when(agendaEventAttendeeService.getEventAttendees(EVENT_ID)).thenReturn(new EventAttendeeList(Collections.emptyList()));
    Identity johnIdentity = Mockito.mock(Identity.class);
    when(johnIdentity.getIdentityId()).thenReturn(300L);
    when(identityManager.getOrCreateUserIdentity("john")).thenReturn(johnIdentity);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event event = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(event);
    when(agendaEventService.getEventById(EVENT_ID)).thenReturn(event);
    return event;
  }

  // --- date polls happy paths --------------------------------------------------

  @Test
  void createDatePollSucceedsWithRanking() throws Exception {
    when(userAcl.hasPermission(any(),
                               eq(String.valueOf(SPACE_ID)),
                               any(),
                               any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    when(userAcl.hasAccessPermission(any(), eq("800"), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    when(identityManager.getIdentity(USER_IDENTITY_ID)).thenReturn(currentUserIdentityMock);
    when(currentUserIdentityMock.isUser()).thenReturn(true);
    when(currentUserIdentityMock.getRemoteId()).thenReturn(USERNAME);
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(Collections.emptyList());
    Event created = buildEvent(800L, CALENDAR_ID, START, END, EventStatus.TENTATIVE);
    when(agendaEventService.createEvent(any(), any(), any(), any(), any(), any(), anyBoolean(), eq(USER_IDENTITY_ID)))
                                                                                                                     .thenReturn(created);
    when(agendaEventService.getEventById(eq(800L), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(created);
    when(agendaEventDatePollService.getEventDateOptions(eq(800L), eq(ZoneOffset.UTC))).thenReturn(Collections.emptyList());

    DatePollModel model = tool.createDatePoll(SPACE_ID,
                                              "Team sync",
                                              List.of("2026-07-20T09:00:00Z|2026-07-20T09:30:00Z",
                                                      "2026-07-20T10:00:00Z|2026-07-20T10:30:00Z"),
                                              null,
                                              null,
                                              true,
                                              null);

    assertNotNull(model);
    assertEquals(800L, model.getEventId());
  }

  @Test
  void createDatePollWithInvalidSlotFormatFails() throws Exception {
    when(userAcl.hasPermission(any(),
                               eq(String.valueOf(SPACE_ID)),
                               any(),
                               any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    assertThrows(IllegalArgumentException.class,
                 () -> tool.createDatePoll(SPACE_ID, "poll", List.of("not-a-valid-slot"), null, null, false, null));
  }

  @Test
  void voteDatePollSucceedsAndReturnsResultsWithVoters() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    Event event = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.TENTATIVE);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(event);
    EventDateOption option = new EventDateOption(10L, EVENT_ID, START, END, false, true, List.of(USER_IDENTITY_ID));
    when(agendaEventDatePollService.getEventDateOptions(eq(EVENT_ID), eq(ZoneOffset.UTC))).thenReturn(List.of(option));
    when(identityManager.getIdentity(USER_IDENTITY_ID)).thenReturn(currentUserIdentityMock);
    when(currentUserIdentityMock.isUser()).thenReturn(true);
    when(currentUserIdentityMock.getRemoteId()).thenReturn(USERNAME);

    DatePollModel model = tool.voteDatePoll(EVENT_ID, List.of(10L));

    assertEquals(1, model.getOptions().size());
    assertEquals(1, model.getOptions().get(0).getVoteCount());
    assertEquals(List.of(USERNAME), model.getOptions().get(0).getVoters());
    verify(agendaEventDatePollService, times(1)).saveEventVotes(EVENT_ID, List.of(10L), USER_IDENTITY_ID);
  }

  @Test
  void getDatePollResultsSucceedsWithNoVoters() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    Event event = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.TENTATIVE);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(event);
    EventDateOption option = new EventDateOption(10L, EVENT_ID, START, END, false, false, null);
    when(agendaEventDatePollService.getEventDateOptions(eq(EVENT_ID), eq(ZoneOffset.UTC))).thenReturn(List.of(option));

    DatePollModel model = tool.getDatePollResults(EVENT_ID);

    assertEquals(1, model.getOptions().size());
    assertEquals(0, model.getOptions().get(0).getVoteCount());
    assertTrue(model.getOptions().get(0).getVoters().isEmpty());
  }

  @Test
  void getDatePollResultsNotFoundFails() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(null);
    assertThrows(ObjectNotFoundException.class, () -> tool.getDatePollResults(EVENT_ID));
  }

  @Test
  void confirmDatePollSucceeds() throws Exception {
    EventDateOption option = new EventDateOption(10L, EVENT_ID, START, END, false, false, null);
    when(agendaEventDatePollService.getEventDateOption(eq(10L), eq(ZoneOffset.UTC))).thenReturn(option);
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event event = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(event);

    AgendaEventModel model = tool.confirmDatePoll(10L);

    assertNotNull(model);
    assertTrue(model.getConflicts().isAllAvailable());
    verify(agendaEventService, times(1)).selectEventDateOption(EVENT_ID, 10L, USER_IDENTITY_ID);
  }

  @Test
  void confirmDatePollNotFoundFails() {
    when(agendaEventDatePollService.getEventDateOption(eq(10L), eq(ZoneOffset.UTC))).thenReturn(null);
    assertThrows(ObjectNotFoundException.class, () -> tool.confirmDatePoll(10L));
  }

  // --- free/busy + suggestions --------------------------------------------------

  @Test
  void getAvailabilityMergesOverlappingBusyIntervalsAndComputesFreeBlocks() throws Exception {
    Event a = buildEvent(1L,
                        CALENDAR_ID,
                        ZonedDateTime.of(2026, 7, 20, 9, 0, 0, 0, ZoneOffset.UTC),
                        ZonedDateTime.of(2026, 7, 20, 10, 0, 0, 0, ZoneOffset.UTC),
                        EventStatus.CONFIRMED);
    Event b = buildEvent(2L,
                        CALENDAR_ID,
                        ZonedDateTime.of(2026, 7, 20, 9, 30, 0, 0, ZoneOffset.UTC),
                        ZonedDateTime.of(2026, 7, 20, 10, 30, 0, 0, ZoneOffset.UTC),
                        EventStatus.CONFIRMED);
    Event c = buildEvent(3L,
                        CALENDAR_ID,
                        ZonedDateTime.of(2026, 7, 20, 14, 0, 0, 0, ZoneOffset.UTC),
                        ZonedDateTime.of(2026, 7, 20, 15, 0, 0, 0, ZoneOffset.UTC),
                        EventStatus.CONFIRMED);
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(List.of(a, b, c));

    List<AvailabilityModel> result =
                                    tool.getAvailability(List.of(USERNAME), "2026-07-20T08:00:00Z", "2026-07-20T20:00:00Z", null);

    assertEquals(1, result.size());
    AvailabilityModel availability = result.get(0);
    assertEquals(2, availability.getBusy().size());
    assertEquals(3, availability.getFree().size());
  }

  @Test
  void getAvailabilityFullyBusyWindowYieldsNoFreeBlocks() throws Exception {
    Event fullyBusy = buildEvent(4L,
                                CALENDAR_ID,
                                ZonedDateTime.of(2026, 7, 20, 8, 0, 0, 0, ZoneOffset.UTC),
                                ZonedDateTime.of(2026, 7, 20, 10, 0, 0, 0, ZoneOffset.UTC),
                                EventStatus.CONFIRMED);
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(List.of(fullyBusy));

    List<AvailabilityModel> result =
                                    tool.getAvailability(List.of(USERNAME), "2026-07-20T08:00:00Z", "2026-07-20T10:00:00Z", null);

    assertEquals(1, result.size());
    assertTrue(result.get(0).getFree().isEmpty());
  }

  @Test
  void getAvailabilitySkipsUnknownUsernames() throws Exception {
    when(identityManager.getOrCreateUserIdentity("ghost")).thenReturn(null);

    List<AvailabilityModel> result =
                                    tool.getAvailability(List.of("ghost"), "2026-07-20T08:00:00Z", "2026-07-20T20:00:00Z", null);

    assertTrue(result.isEmpty());
  }

  @Test
  void getAvailabilityOfAnotherUserIsRefused() throws Exception {
    Identity colleague = Mockito.mock(Identity.class);
    when(colleague.getIdentityId()).thenReturn(400L);
    when(colleague.getId()).thenReturn("400");
    when(colleague.isUser()).thenReturn(true);
    when(identityManager.getOrCreateUserIdentity("colleague")).thenReturn(colleague);
    when(identityManager.getIdentity("400")).thenReturn(colleague);
    // Stubbed so that, with the guard gone, the call would succeed and the
    // assertion below is what fails.
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), anyLong()))
                                                                            .thenReturn(List.of(buildEvent(9L,
                                                                                                           CALENDAR_ID,
                                                                                                           START,
                                                                                                           END,
                                                                                                           EventStatus.CONFIRMED)));

    assertThrows(IllegalAccessException.class,
                 () -> tool.getAvailability(List.of("colleague"), "2026-07-20T08:00:00Z", "2026-07-20T20:00:00Z", null));
  }

  @Test
  void suggestMeetingTimeWithAnotherAttendeeIsRefused() throws Exception {
    Identity colleague = Mockito.mock(Identity.class);
    when(colleague.getIdentityId()).thenReturn(400L);
    when(colleague.getId()).thenReturn("400");
    when(colleague.isUser()).thenReturn(true);
    when(identityManager.getOrCreateUserIdentity("colleague")).thenReturn(colleague);
    when(identityManager.getIdentity("400")).thenReturn(colleague);
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), anyLong())).thenReturn(Collections.emptyList());

    assertThrows(IllegalAccessException.class,
                 () -> tool.suggestMeetingTime(List.of(USERNAME, "colleague"),
                                               30,
                                               "2026-07-20T09:00:00Z",
                                               "2026-07-20T13:00:00Z",
                                               null, null));
  }

  /**
   * Under a space scope, availability is read for the members of that space
   * only: the call names the scope's space (the space scope fills it in),
   * every user asked about is a member, and the whole call is refused on the
   * first who isn't, before any calendar is read. Another space, no space, or
   * an identity that can't be read is refused too.
   * Mutants: the member check removed; the scope comparison removed; an
   * unreadable identity taken as unlimited.
   */
  @Test
  void availabilityUnderASpaceScopeIsReadForItsMembersOnly() throws Exception {
    org.exoplatform.social.core.space.model.Space space = Mockito.mock(org.exoplatform.social.core.space.model.Space.class);
    when(spaceService.getSpaceById(SPACE_ID)).thenReturn(space);
    when(spaceService.isMember(space, USERNAME)).thenReturn(true);
    when(spaceService.isMember(space, "outsider")).thenReturn(false);
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(SPACE_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(Collections.emptyList());
    scopeSpaceId = SPACE_ID;

    assertEquals(1, tool.getAvailability(List.of(USERNAME), "2026-07-20T08:00:00Z", "2026-07-20T20:00:00Z", SPACE_ID).size());
    assertEquals(8,
                 tool.suggestMeetingTime(List.of(USERNAME), 30, "2026-07-20T09:00:00Z", "2026-07-20T13:00:00Z", null, SPACE_ID)
                     .size());
    verify(agendaEventService, Mockito.times(2)).getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID));

    IllegalAccessException refused = assertThrows(IllegalAccessException.class,
                                                  () -> tool.getAvailability(List.of(USERNAME, "outsider"),
                                                                             "2026-07-20T08:00:00Z",
                                                                             "2026-07-20T20:00:00Z",
                                                                             SPACE_ID));
    assertTrue(refused.getMessage().contains("'outsider'"), refused.getMessage());
    assertThrows(IllegalAccessException.class,
                 () -> tool.suggestMeetingTime(List.of("outsider"), 30, "2026-07-20T09:00:00Z", "2026-07-20T13:00:00Z", null, SPACE_ID));
    assertThrows(IllegalAccessException.class,
                 () -> tool.getAvailability(List.of(USERNAME), "2026-07-20T08:00:00Z", "2026-07-20T20:00:00Z", SPACE_ID + 1));
    assertThrows(IllegalAccessException.class,
                 () -> tool.suggestMeetingTime(List.of(USERNAME), 30, "2026-07-20T09:00:00Z", "2026-07-20T13:00:00Z", null, null));
    scopeSpaceId = null;
    scopeUnreadable = true;
    assertThrows(IllegalAccessException.class,
                 () -> tool.getAvailability(List.of(USERNAME), "2026-07-20T08:00:00Z", "2026-07-20T20:00:00Z", null));
    verify(agendaEventService, Mockito.times(2)).getEvents(any(), eq(ZoneOffset.UTC), anyLong());
  }

  /**
   * Outside a space scope, a space named in an availability read must be one
   * the caller reaches, and every user asked about one of its members; with
   * no space, the read is as before.
   * Mutants: the access check removed; the member check removed.
   */
  @Test
  void availabilityNamingASpaceIsReadForItsMembersOnly() throws Exception {
    org.exoplatform.social.core.space.model.Space space = Mockito.mock(org.exoplatform.social.core.space.model.Space.class);
    when(spaceService.getSpaceById(SPACE_ID)).thenReturn(space);
    when(spaceService.isMember(space, USERNAME)).thenReturn(true);
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(Collections.emptyList());

    assertThrows(IllegalAccessException.class,
                 () -> tool.getAvailability(List.of(USERNAME), "2026-07-20T08:00:00Z", "2026-07-20T20:00:00Z", SPACE_ID));
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(SPACE_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    assertEquals(1, tool.getAvailability(List.of(USERNAME), "2026-07-20T08:00:00Z", "2026-07-20T20:00:00Z", SPACE_ID).size());
    assertThrows(IllegalAccessException.class,
                 () -> tool.suggestMeetingTime(List.of("outsider"), 30, "2026-07-20T09:00:00Z", "2026-07-20T13:00:00Z", null, SPACE_ID));
    assertThrows(IllegalArgumentException.class,
                 () -> tool.getAvailability(List.of(USERNAME), "2026-07-20T08:00:00Z", "2026-07-20T20:00:00Z", 404L));
  }

  @Test
  void suggestMeetingTimeFindsFreeSlotsRespectingMorningConstraint() throws Exception {
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(Collections.emptyList());

    List<TimeBlockModel> suggestions = tool.suggestMeetingTime(List.of(USERNAME),
                                                               30,
                                                               "2026-07-20T09:00:00Z",
                                                               "2026-07-20T13:00:00Z",
                                                               "mornings only please", null);

    assertEquals(6, suggestions.size());
  }

  @Test
  void suggestMeetingTimeWithoutConstraintsReturnsAllSlots() throws Exception {
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(Collections.emptyList());

    List<TimeBlockModel> suggestions =
                                      tool.suggestMeetingTime(List.of(USERNAME),
                                                              30,
                                                              "2026-07-20T09:00:00Z",
                                                              "2026-07-20T13:00:00Z",
                                                              null, null);

    assertEquals(8, suggestions.size());
  }

  // --- attendees / response / reminders / conference / search -----------------

  @Test
  void getEventAttendeesWithoutEventIdFails() {
    assertThrows(IllegalArgumentException.class, () -> tool.getEventAttendees(0L));
  }

  @Test
  void getEventAttendeesPublicSucceeds() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    Event event = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEventById(EVENT_ID, ZoneOffset.UTC, USER_IDENTITY_ID)).thenReturn(event);
    when(agendaEventAttendeeService.getEventAttendees(EVENT_ID))
                                                                .thenReturn(new EventAttendeeList(List.of(new EventAttendee(1L,
                                                                                                                            0L,
                                                                                                                            EventAttendeeResponse.ACCEPTED))));

    List<AgendaEventAttendeeModel> attendees = tool.getEventAttendees(EVENT_ID);

    assertEquals(1, attendees.size());
    assertEquals(EventAttendeeResponse.ACCEPTED, attendees.get(0).getResponse());
  }

  /**
   * A private event of a calendar shared with the user (EXO-90357) comes back
   * masked from the checked read, and the tool then names nobody: the
   * attendees are content, read again by identifier, and the read as the user
   * is what tells the tool not to.
   */
  @Test
  void getEventAttendeesOfAMaskedEventNamesNobody() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    Event event = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    event.setMasked(true);
    when(agendaEventService.getEventById(EVENT_ID, ZoneOffset.UTC, USER_IDENTITY_ID)).thenReturn(event);
    when(agendaEventAttendeeService.getEventAttendees(EVENT_ID))
                                                                .thenReturn(new EventAttendeeList(List.of(new EventAttendee(1L,
                                                                                                                            0L,
                                                                                                                            EventAttendeeResponse.ACCEPTED))));

    assertTrue(tool.getEventAttendees(EVENT_ID).isEmpty());
    Mockito.verify(agendaEventAttendeeService, Mockito.never()).getEventAttendees(EVENT_ID);
  }

  /**
   * The conference link of a masked event is withheld with the rest of its
   * content (EXO-90357).
   */
  @Test
  void getEventConferenceOfAMaskedEventGivesNone() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    Event event = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    event.setMasked(true);
    when(agendaEventService.getEventById(EVENT_ID, ZoneOffset.UTC, USER_IDENTITY_ID)).thenReturn(event);
    EventConference conference = new EventConference();
    conference.setUrl("https://meet.example/room");
    when(agendaEventConferenceService.getEventConferences(EVENT_ID)).thenReturn(List.of(conference));

    ConferenceModel model = tool.getEventConference(EVENT_ID);

    assertNull(model.getUrl());
    assertNull(model.getType());
  }

  @Test
  void respondToAgendaEventWithoutResponseFails() {
    assertThrows(IllegalArgumentException.class, () -> tool.respondToAgendaEvent(EVENT_ID, " ", null));
  }

  @Test
  void respondToAgendaEventRejectsNeedsAction() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    assertThrows(IllegalArgumentException.class, () -> tool.respondToAgendaEvent(EVENT_ID, "needs_action", null));
  }

  /**
   * A place on a waiting list is what a Yes becomes on a full date, never an
   * answer the tool may send: an explicit WAITING is refused like NEEDS_ACTION,
   * with the same sentence, and nothing reaches the Service.
   * <p>
   * The event is stubbed as for a successful answer, so that a tool which let
   * WAITING through would answer and return normally rather than fail on a
   * missing event.
   * <p>
   * Mutation note: with WAITING removed from the refused values, the answer
   * is sent and nothing is thrown.
   */
  @Test
  void respondToAgendaEventRejectsWaiting() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event fetched = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(fetched);

    IllegalArgumentException refusal = assertThrows(IllegalArgumentException.class,
                                                    () -> tool.respondToAgendaEvent(EVENT_ID, "waiting", null));

    assertEquals("Response WAITING isn't allowed, use ACCEPTED, DECLINED or TENTATIVE", refusal.getMessage());
    verify(agendaEventAttendeeService, never()).sendEventResponse(anyLong(), anyLong(), any());
  }

  @Test
  void respondToAgendaEventSucceeds() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event fetched = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(fetched);

    AgendaEventModel model = tool.respondToAgendaEvent(EVENT_ID, "tentative", "on my way");

    assertNotNull(model);
    verify(agendaEventAttendeeService,
          times(1)).sendEventResponse(EVENT_ID, USER_IDENTITY_ID, EventAttendeeResponse.TENTATIVE);
  }

  /**
   * eXIP 7.3.0.20 Open Event, US06 (EXO-90517): a date that was individually
   * modified has a row of its own and may carry its own open state, which the
   * model must report — reading the series instead would show one state and let
   * the caller answer under another. Until US06 the flag belonged to the series
   * alone and this test asserted the opposite; the contract changed when a
   * change on a series stopped deleting the dates modified under it.
   */
  @Test
  void getAgendaEventByIdOfAnOccurrenceCarriesItsOwnOpenFlag() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    long parentId = 41L;
    Event parent = buildEvent(parentId, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    parent.setOpen(false);
    Event occurrence = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    occurrence.setParentId(parentId);
    // This date alone was opened, its series stays locked
    occurrence.setOpen(true);
    when(agendaEventService.getEventById(eq(EVENT_ID), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(occurrence);
    when(agendaEventService.getEventById(parentId)).thenReturn(parent);

    AgendaEventModel model = tool.getAgendaEventById(EVENT_ID);

    assertEquals(Boolean.TRUE, model.getOpen());
    verify(agendaEventService, never()).getEventById(parentId);
  }

  @Test
  void setEventRemindersSucceeds() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    Event event = buildEvent(EVENT_ID, CALENDAR_ID, START, END, EventStatus.CONFIRMED);
    when(agendaEventService.getEventById(EVENT_ID)).thenReturn(event);
    when(agendaEventReminderService.getEventReminders(EVENT_ID,
                                                      USER_IDENTITY_ID)).thenReturn(List.of(new EventReminder(USER_IDENTITY_ID,
                                                                                                              30,
                                                                                                              ReminderPeriodType.MINUTE)));

    List<String> reminders = tool.setEventReminders(EVENT_ID, List.of("30 MINUTE", "1 DAY"));

    assertEquals(1, reminders.size());
    assertEquals("30 MINUTE", reminders.get(0));
    verify(agendaEventReminderService, times(1)).saveEventReminders(eq(event), any(), eq(USER_IDENTITY_ID));
  }

  @Test
  void setEventRemindersWithInvalidFormatFails() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    assertThrows(IllegalArgumentException.class, () -> tool.setEventReminders(EVENT_ID, List.of("garbage")));
  }

  @Test
  void getEventConferenceSucceeds() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    when(agendaEventService.getEventById(EVENT_ID, ZoneOffset.UTC, USER_IDENTITY_ID))
                                                                                     .thenReturn(buildEvent(EVENT_ID,
                                                                                                            CALENDAR_ID,
                                                                                                            START,
                                                                                                            END,
                                                                                                            EventStatus.CONFIRMED));
    EventConference conference = new EventConference();
    conference.setType("jitsi");
    conference.setUrl("https://meet.example/room");
    when(agendaEventConferenceService.getEventConferences(EVENT_ID)).thenReturn(List.of(conference));

    ConferenceModel model = tool.getEventConference(EVENT_ID);

    assertEquals("jitsi", model.getType());
    assertEquals("https://meet.example/room", model.getUrl());
  }

  @Test
  void getEventConferenceReturnsEmptyModelWhenNone() throws Exception {
    when(userAcl.hasAccessPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    when(agendaEventConferenceService.getEventConferences(EVENT_ID)).thenReturn(Collections.emptyList());

    ConferenceModel model = tool.getEventConference(EVENT_ID);

    assertNull(model.getType());
    assertNull(model.getUrl());
  }

  @Test
  void setEventConferenceSucceedsWithUrl() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);

    ConferenceModel model = tool.setEventConference(EVENT_ID, "https://meet.example/x", null);

    assertEquals("web", model.getType());
    assertEquals("https://meet.example/x", model.getUrl());
    verify(agendaEventConferenceService, times(1)).saveEventConferences(eq(EVENT_ID), any());
  }

  /**
   * The tool hands the link to the conference service, which refuses a link
   * running a script before anything is stored: the refusal reaches the
   * agent, and the storage is never written.
   */
  @Test
  void setEventConferenceWithAScriptLinkIsRefused() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);
    AgendaEventConferenceStorage conferenceStorage = Mockito.mock(AgendaEventConferenceStorage.class);
    AgendaEventConferenceServiceImpl conferenceService = new AgendaEventConferenceServiceImpl(conferenceStorage,
                                                                                              Mockito.mock(ListenerService.class),
                                                                                              Mockito.mock(SettingService.class),
                                                                                              null);
    when(agendaEventConferenceService.saveEventConferences(anyLong(), any())).thenAnswer(invocation -> conferenceService.saveEventConferences(invocation.getArgument(0),
                                                                                                                                          invocation.getArgument(1)));

    for (String url : ConferenceLinkSchemeTest.SCRIPT_URLS) {
      assertThrows(IllegalArgumentException.class, () -> tool.setEventConference(EVENT_ID, url, null), url);
    }
    verify(conferenceStorage, never()).saveEventConference(any());
  }

  @Test
  void setEventConferenceWithBlankUrlRemovesConference() throws Exception {
    when(userAcl.hasEditPermission(any(), eq(String.valueOf(EVENT_ID)), any(org.exoplatform.services.security.Identity.class))).thenReturn(true);

    ConferenceModel model = tool.setEventConference(EVENT_ID, " ", null);

    assertNull(model.getType());
    assertNull(model.getUrl());
    verify(agendaEventConferenceService, times(1)).saveEventConferences(EVENT_ID, Collections.emptyList());
  }

  @Test
  void searchAgendaEventsSucceeds() {
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    EventSearchResult result = new EventSearchResult();
    result.setId(EVENT_ID);
    result.setCalendarId(CALENDAR_ID);
    result.setCreatorId(0L);
    result.setStart(START);
    result.setEnd(END);
    result.setSummary("Kickoff");
    when(agendaEventService.search(any())).thenReturn(List.of(result));

    List<AgendaEventModel> models = tool.searchAgendaEvents("kickoff", null, null, null);

    assertEquals(1, models.size());
    assertEquals("Kickoff", models.get(0).getSummary());
  }

  @Test
  void searchAgendaEventsFiltersOutOfRangeResults() {
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    EventSearchResult result = new EventSearchResult();
    result.setId(EVENT_ID);
    result.setCalendarId(CALENDAR_ID);
    result.setCreatorId(0L);
    result.setStart(START);
    result.setEnd(END);
    result.setSummary("Old meeting");
    when(agendaEventService.search(any())).thenReturn(List.of(result));

    List<AgendaEventModel> models =
                                  tool.searchAgendaEvents("meeting", "2026-08-01T00:00:00Z", "2026-08-02T00:00:00Z", null);

    assertTrue(models.isEmpty());
  }

  /**
   * A scoped listing whose space can't be resolved reads nothing, and never the user's whole agenda.
   */
  @Test
  void getAgendaEventsOfAMissingOrUnviewableSpaceReturnsNoEvents() throws Exception {
    try (MockedStatic<SpaceUtils> spaceUtils = Mockito.mockStatic(SpaceUtils.class)) {
      spaceUtils.when(() -> SpaceUtils.getSpaceIdentityIds(any(), any())).thenReturn(Collections.emptyList());

      AgendaEventCollectionModel model = tool.getAgendaEvents(null, null, SPACE_ID, null);

      assertTrue(model.getEvents().isEmpty());
      verify(agendaEventService, never()).getEvents(any(), any(), anyLong());
    }
  }

  /**
   * A scoped search whose space can't be resolved finds nothing, and never the user's whole agenda.
   */
  @Test
  void searchAgendaEventsOfAMissingOrUnviewableSpaceReturnsNoEvents() {
    try (MockedStatic<SpaceUtils> spaceUtils = Mockito.mockStatic(SpaceUtils.class)) {
      spaceUtils.when(() -> SpaceUtils.getSpaceIdentityIds(any(), any())).thenReturn(Collections.emptyList());

      List<AgendaEventModel> models = tool.searchAgendaEvents("kickoff", null, null, SPACE_ID);

      assertTrue(models.isEmpty());
      verify(agendaEventService, never()).search(any());
    }
  }

  /**
   * A scoped search keeps the events of the space's own calendar and drops the one of a personal calendar that
   * invites the space.
   */
  @Test
  void searchAgendaEventsOfASpaceKeepsOnlyTheEventsOfItsCalendar() {
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    long personalCalendarId = 77L;
    Calendar personal = new Calendar();
    personal.setId(personalCalendarId);
    personal.setOwnerId(USER_IDENTITY_ID);
    when(agendaCalendarService.getCalendarById(personalCalendarId)).thenReturn(personal);
    EventSearchResult ofTheSpace = new EventSearchResult();
    ofTheSpace.setId(EVENT_ID);
    ofTheSpace.setCalendarId(CALENDAR_ID);
    ofTheSpace.setStart(START);
    ofTheSpace.setEnd(END);
    ofTheSpace.setSummary("Space event");
    EventSearchResult invitingTheSpace = new EventSearchResult();
    invitingTheSpace.setId(EVENT_ID + 1);
    invitingTheSpace.setCalendarId(personalCalendarId);
    invitingTheSpace.setStart(START);
    invitingTheSpace.setEnd(END);
    invitingTheSpace.setSummary("Personal event inviting the space");
    when(agendaEventService.search(any())).thenReturn(List.of(ofTheSpace, invitingTheSpace));

    try (MockedStatic<SpaceUtils> spaceUtils = Mockito.mockStatic(SpaceUtils.class)) {
      spaceUtils.when(() -> SpaceUtils.getSpaceIdentityIds(any(), any()))
                .thenReturn(List.of(String.valueOf(OWNER_IDENTITY_ID)));

      List<AgendaEventModel> models = tool.searchAgendaEvents("event", null, null, SPACE_ID);

      assertEquals(1, models.size());
      assertEquals("Space event", models.get(0).getSummary());
    }
  }

  @SuppressWarnings("unused")
  private Event mockEvent() {
    return Mockito.mock(Event.class);
  }


  // --- get_schedule_conflicts ----------------------------------------------

  @Test
  void getScheduleConflictsWithoutAWindowFails() {
    assertThrows(IllegalArgumentException.class, () -> tool.getScheduleConflicts(null, WINDOW_END_TEXT));
    assertThrows(IllegalArgumentException.class, () -> tool.getScheduleConflicts(WINDOW_START_TEXT, " "));
  }

  @Test
  void getScheduleConflictsReportsOneGroupWithWhatTheCallerNeeds() throws Exception {
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event mine = buildEvent(601L, CALENDAR_ID, at(9), at(11), EventStatus.CONFIRMED);
    mine.setCreatorId(USER_IDENTITY_ID);
    Event theirs = buildEvent(602L, CALENDAR_ID, at(10), at(12), EventStatus.CONFIRMED);
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(List.of(mine, theirs));

    ScheduleConflictsModel model = tool.getScheduleConflicts(WINDOW_START_TEXT, WINDOW_END_TEXT);

    assertNotNull(model);
    assertEquals(WINDOW_START_TEXT, model.getFromDate());
    assertEquals(WINDOW_END_TEXT, model.getToDate());
    assertFalse(model.isTruncated());
    assertEquals(1, model.getConflicts().size());
    List<ScheduleConflictEventModel> events = model.getConflicts().get(0).getEvents();
    assertEquals(2, events.size());
    assertEquals(601L, events.get(0).getEventId());
    assertEquals("summary", events.get(0).getSummary());
    assertNotNull(events.get(0).getStart());
    assertNotNull(events.get(0).getUrl());
    assertEquals(SPACE_ID, events.get(0).getSpaceId());
    assertTrue(events.get(0).isCreatedByMe());
    assertFalse(events.get(1).isCreatedByMe());
  }

  /**
   * The whole point of moving the arithmetic server-side: 09:00 - 10:00
   * followed by 10:00 - 11:00 comes back as nothing to report.
   */
  @Test
  void getScheduleConflictsReportsNothingForBackToBackEvents() throws Exception {
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID)))
                                                                                       .thenReturn(List.of(buildEvent(601L,
                                                                                                                      CALENDAR_ID,
                                                                                                                      at(9),
                                                                                                                      at(10),
                                                                                                                      EventStatus.CONFIRMED),
                                                                                                           buildEvent(602L,
                                                                                                                      CALENDAR_ID,
                                                                                                                      at(10),
                                                                                                                      at(11),
                                                                                                                      EventStatus.CONFIRMED)));

    assertTrue(tool.getScheduleConflicts(WINDOW_START_TEXT, WINDOW_END_TEXT).getConflicts().isEmpty());
  }

  /**
   * A materialised occurrence has no id of its own, so what is published is
   * the series id plus the occurrence's date — the pair the write tools that
   * act on a single occurrence expect.
   */
  @Test
  void getScheduleConflictsPublishesTheSeriesIdOfAnOccurrence() throws Exception {
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event occurrence = buildEvent(0L, CALENDAR_ID, at(9), at(11), EventStatus.CONFIRMED);
    occurrence.setParentId(900L);
    occurrence.setOccurrence(new EventOccurrence(at(9)));
    Event other = buildEvent(602L, CALENDAR_ID, at(10), at(12), EventStatus.CONFIRMED);
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(List.of(occurrence, other));

    ScheduleConflictEventModel reported;
    try (MockedStatic<NotificationUtils> notificationUtils = Mockito.mockStatic(NotificationUtils.class)) {
      notificationUtils.when(() -> NotificationUtils.getEventURL(occurrence, at(9))).thenReturn("link-of-the-date");
      reported = tool.getScheduleConflicts(WINDOW_START_TEXT, WINDOW_END_TEXT).getConflicts().get(0).getEvents().get(0);
    }

    assertEquals(900L, reported.getEventId());
    assertNotNull(reported.getOccurrenceId());
    assertEquals("link-of-the-date", reported.getUrl());
  }

  /**
   * A date of a series that doesn't say which date it is is linked by its
   * series, never by the id 0, which opens nothing.
   * Mutant: the link by the date's own id.
   */
  @Test
  void aDateOfASeriesWithoutItsDateIsLinkedByItsSeries() throws Exception {
    stubSpaceCalendarChain(SPACE_ID, SPACE_PRETTY_NAME, OWNER_IDENTITY_ID, CALENDAR_ID);
    Event undated = buildEvent(0L, CALENDAR_ID, at(9), at(11), EventStatus.CONFIRMED);
    undated.setParentId(900L);
    Event other = buildEvent(602L, CALENDAR_ID, at(10), at(12), EventStatus.CONFIRMED);
    when(agendaEventService.getEvents(any(), eq(ZoneOffset.UTC), eq(USER_IDENTITY_ID))).thenReturn(List.of(undated, other));
    when(permanentLinkService.getLink(any())).thenAnswer(invocation -> "/link-of-"
        + invocation.<PermanentLinkObject> getArgument(0).getObjectId());

    ScheduleConflictEventModel reported = tool.getScheduleConflicts(WINDOW_START_TEXT, WINDOW_END_TEXT)
                                              .getConflicts()
                                              .get(0)
                                              .getEvents()
                                              .get(0);

    assertEquals(900L, reported.getEventId());
    assertNull(reported.getOccurrenceId());
    assertTrue(reported.getUrl().endsWith("link-of-900"), reported.getUrl());
  }

  private ZonedDateTime at(int hour) {
    return ZonedDateTime.of(2026, 7, 20, hour, 0, 0, 0, ZoneOffset.UTC);
  }


}
