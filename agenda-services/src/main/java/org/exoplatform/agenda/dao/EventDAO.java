/*
 * Copyright (C) 2020 eXo Platform SAS.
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
package org.exoplatform.agenda.dao;

import java.util.*;
import java.util.stream.Collectors;

import jakarta.persistence.*;

import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.entity.CalendarEntity;
import org.exoplatform.agenda.entity.EventEntity;
import org.exoplatform.agenda.model.PendingEventCalendar;
import org.exoplatform.commons.api.persistence.ExoTransactional;
import org.exoplatform.commons.persistence.impl.GenericDAOJPAImpl;

public class EventDAO extends GenericDAOJPAImpl<EventEntity, Long> {

  private static final int    DEFAULT_LIMIT      = 10;

  private static final String EVENT_ID_PARAMETER = "eventId";

  private EventConferenceDAO eventConferenceDAO;

  private EventAttendeeDAO   eventAttendeeDAO;

  private EventReminderDAO   eventReminderDAO;

  private EventRecurrenceDAO eventRecurrenceDAO;

  private RemoteEventDAO     remoteEventDAO;

  private EventDateOptionDAO dateOptionDAO;

  private EventDatePollDAO   datePollDAO;

  public EventDAO(EventConferenceDAO eventConferenceDAO,
                  EventAttendeeDAO eventAttendeeDAO,
                  EventReminderDAO eventReminderDAO,
                  EventRecurrenceDAO eventRecurrenceDAO,
                  RemoteEventDAO remoteEventDAO,
                  EventDateOptionDAO dateOptionDAO,
                  EventDatePollDAO datePollDAO) {
    this.eventConferenceDAO = eventConferenceDAO;
    this.eventAttendeeDAO = eventAttendeeDAO;
    this.eventReminderDAO = eventReminderDAO;
    this.eventRecurrenceDAO = eventRecurrenceDAO;
    this.remoteEventDAO = remoteEventDAO;
    this.dateOptionDAO = dateOptionDAO;
    this.datePollDAO = datePollDAO;
  }

  @Override
  @ExoTransactional
  public void delete(EventEntity entity) {
    if (entity == null) {
      throw new IllegalArgumentException("Entity is mandatory");
    }
    if (entity.getId() == null) {
      throw new IllegalArgumentException("Entity with valid identifier is mandatory");
    }
    this.eventConferenceDAO.deleteEventConferences(entity.getId());
    this.eventAttendeeDAO.deleteEventAttendees(entity.getId());
    this.eventReminderDAO.deleteEventReminders(entity.getId());
    this.eventRecurrenceDAO.deleteEventRecurrences(entity.getId());
    this.remoteEventDAO.deleteRemoteEvents(entity.getId());
    this.datePollDAO.deleteEventPoll(entity.getId());
    this.dateOptionDAO.deleteEventDateOptions(entity.getId());

    super.delete(entity);
  }

  public void deleteCalendarEvents(long calendarId) {
    this.eventConferenceDAO.deleteCalendarConferences(calendarId);
    this.eventAttendeeDAO.deleteCalendarAttendees(calendarId);
    this.eventReminderDAO.deleteCalendarReminders(calendarId);
    this.eventRecurrenceDAO.deleteCalendarRecurrences(calendarId);
    this.remoteEventDAO.deleteCalendarRemoteEvents(calendarId);

    List<Long> calendarEventIds = getCalendarEventIds(calendarId);
    for (Long eventId : calendarEventIds) {
      this.datePollDAO.deleteEventPoll(eventId);
      this.dateOptionDAO.deleteEventDateOptions(eventId);
    }

    // Ensure to delete all entities on DB to avoid having a DB constraint error
    if (getEntityManager().getTransaction() != null && getEntityManager().getTransaction().isActive()) {
      getEntityManager().getTransaction().commit();
    }

    executeDeleteCalendarEventsQuery(calendarId);
  }

  /**
   * Moves all events of a calendar to another calendar in a single bulk
   * update, keeping every event row (and its attendees, reminders,
   * conferences, recurrences and remote identifiers) untouched apart from its
   * calendar membership.
   *
   * @param fromCalendarId technical identifier of the calendar the events are
   *          moved away from
   * @param toCalendarId technical identifier of the calendar receiving the
   *          events
   * @return {@link List} of technical identifiers of the moved events, empty
   *         when the source calendar had no events
   */
  @ExoTransactional
  public List<Long> moveCalendarEvents(long fromCalendarId, long toCalendarId) {
    List<Long> calendarEventIds = getCalendarEventIds(fromCalendarId);
    if (calendarEventIds.isEmpty()) {
      return calendarEventIds;
    }
    Query moveEventsQuery = getEntityManager().createNamedQuery("AgendaEvent.moveCalendarEvents");
    moveEventsQuery.setParameter("calendar", getEntityManager().getReference(CalendarEntity.class, toCalendarId));
    moveEventsQuery.setParameter("calendarId", fromCalendarId);
    moveEventsQuery.executeUpdate();
    // Bulk JPQL updates bypass the persistence context, detach any already
    // loaded event entity to avoid serving stale calendar membership
    getEntityManager().clear();
    return calendarEventIds;
  }

  /**
   * Deletes an event whose attendees, conferences or reminders may have been
   * read through this persistence context. They are deleted in bulk, which
   * leaves such instances managed and pointing at a removed event when the
   * context is flushed, so the pending changes are flushed and the context
   * cleared first. The clear detaches <b>every</b> entity the persistence
   * context holds, not only this event's children: a caller must not keep a
   * managed entity across this call and rely on dirty checking or on a lazy
   * collection of it afterwards.
   *
   * @param eventId the event to delete
   * @return the deleted entity, null when there was none
   */
  public EventEntity deleteEventAfterRead(long eventId) {
    getEntityManager().flush();
    getEntityManager().clear();
    return deleteEvent(eventId);
  }

  public EventEntity deleteEvent(long eventId) {
    EventEntity eventEntity = find(eventId);
    if (eventEntity == null) {
      return null;
    }

    List<Long> childEventIds = this.getChildEvents(eventId);
    for (Long childEventId : childEventIds) {
      this.deleteEvent(childEventId);
    }

    this.eventConferenceDAO.deleteEventConferences(eventId);
    this.eventAttendeeDAO.deleteEventAttendees(eventId);
    this.eventReminderDAO.deleteEventReminders(eventId);
    this.remoteEventDAO.deleteRemoteEvents(eventId);

    if (eventEntity.getRecurrence() != null) {
      this.eventRecurrenceDAO.delete(eventEntity.getRecurrence());
      eventEntity.setRecurrence(null);
    }

    delete(eventEntity);

    return eventEntity;
  }

  @Override
  @ExoTransactional
  public EventEntity create(EventEntity entity) {
    entity.setCreatedDate(new Date());
    return super.create(entity);
  }

  @Override
  @ExoTransactional
  public EventEntity update(EventEntity entity) {
    entity.setUpdatedDate(new Date());
    return super.update(entity);
  }

  @Override
  public void deleteAll() {
    throw new UnsupportedOperationException();
  }

  @Override
  public void updateAll(List<EventEntity> entities) {
    throw new UnsupportedOperationException();
  }

  @ExoTransactional
  public void executeDeleteCalendarEventsQuery(long calendarId) {
    Query deleteEventsQuery = getEntityManager().createNamedQuery("AgendaEvent.deleteCalendarEvents");
    deleteEventsQuery.setParameter("calendarId", calendarId);
    deleteEventsQuery.executeUpdate();
  }

  /**
   * Retrieves the identifiers of the events matching a period and the given
   * owner, attendee and response criteria.
   *
   * @param startDate beginning of the period, mandatory
   * @param endDate end of the period, {@code null} for an open period
   * @param ownerIds identity identifiers of the calendar owners to keep, empty
   *          or {@code null} to keep every owner
   * @param attendeeIds identity identifiers to filter on attendees, empty or
   *          {@code null} to ignore attendees
   * @param responseTypes attendee responses to keep, only used together with
   *          {@code attendeeIds}
   * @param excludedCalendarIds technical identifiers of the calendars whose
   *          events must be left out, whatever the owner criteria kept; empty
   *          or {@code null} to exclude nothing
   * @param limit maximum number of identifiers to return, 0 for no limit
   * @return {@link List} of matching event technical identifiers
   */
  public List<Long> getEventIds(Date startDate,
                                Date endDate,
                                List<Long> ownerIds,
                                List<Long> attendeeIds,
                                List<EventAttendeeResponse> responseTypes,
                                List<Long> excludedCalendarIds,
                                int limit) {
    return getEventIds(startDate, endDate, ownerIds, attendeeIds, responseTypes, excludedCalendarIds, null, limit);
  }

  /**
   * Retrieves the identifiers of the events matching a period and the given
   * owner, attendee and response criteria, plus the events of some calendars
   * whatever those criteria say (EXO-90357).
   * <p>
   * One statement. The owner and attendee criteria form one conjunction, the
   * listed calendars are <em>or</em>-ed with it: an event is kept when it
   * matches the criteria, or when its calendar is listed. The attendee join
   * becomes an outer one when calendars are listed, since an event of a
   * shared calendar has no attendee row for the reader; {@code DISTINCT}
   * keeps an event with several attendee rows once. The exclusion still
   * applies to everything.
   *
   * @param startDate beginning of the period, mandatory
   * @param endDate end of the period, {@code null} for an open period
   * @param ownerIds identity identifiers of the calendar owners to keep, empty
   *          or {@code null} to keep every owner
   * @param attendeeIds identity identifiers to filter on attendees, empty or
   *          {@code null} to ignore attendees
   * @param responseTypes attendee responses to keep, only used together with
   *          {@code attendeeIds}
   * @param excludedCalendarIds technical identifiers of the calendars whose
   *          events must be left out, whatever else keeps them
   * @param calendarIds technical identifiers of the calendars whose events
   *          are kept whatever the owner and attendee criteria say; empty or
   *          {@code null} for none
   * @param limit maximum number of identifiers to return, 0 for no limit
   * @return {@link List} of matching event technical identifiers
   */
  public List<Long> getEventIds(Date startDate, // NOSONAR
                                Date endDate,
                                List<Long> ownerIds,
                                List<Long> attendeeIds,
                                List<EventAttendeeResponse> responseTypes,
                                List<Long> excludedCalendarIds,
                                List<Long> calendarIds,
                                int limit) {
    verifyLimit(endDate, limit);

    boolean filterAttendees = attendeeIds != null && !attendeeIds.isEmpty();
    boolean filterOwners = ownerIds != null && !ownerIds.isEmpty();
    boolean excludeCalendars = excludedCalendarIds != null && !excludedCalendarIds.isEmpty();
    boolean includeCalendars = calendarIds != null && !calendarIds.isEmpty();
    boolean filterResponses = filterAttendees && responseTypes != null && !responseTypes.isEmpty();

    // We avoid to use QueryBuilder to avoid contention,
    // thus we will have to build a specific query for each use case
    StringBuilder jpql = new StringBuilder("SELECT DISTINCT(ev.id), ev.startDate FROM AgendaEvent ev");
    if (filterAttendees) {
      jpql.append(includeCalendars ? " LEFT JOIN ev.attendees att" : " INNER JOIN ev.attendees att");
    }
    jpql.append(" INNER JOIN ev.calendar cal");
    jpql.append(" WHERE ev.status = :status");
    jpql.append(" AND (ev.endDate IS NULL OR ev.endDate >= :start)");
    if (endDate != null) {
      jpql.append(" AND ev.startDate < :end");
    }
    List<String> criteria = new ArrayList<>();
    if (filterOwners) {
      criteria.add("cal.ownerId IN (:ownerIds)");
    }
    if (filterAttendees) {
      criteria.add("att.identityId IN (:attendeeIds)");
      if (filterResponses) {
        criteria.add("att.response IN (:responseTypes)");
      }
    }
    if (!criteria.isEmpty() && includeCalendars) {
      jpql.append(" AND ((").append(String.join(" AND ", criteria)).append(") OR cal.id IN (:calendarIds))");
    } else if (!criteria.isEmpty()) {
      jpql.append(" AND ").append(String.join(" AND ", criteria));
    } else if (includeCalendars) {
      jpql.append(" AND cal.id IN (:calendarIds)");
    }
    if (excludeCalendars) {
      jpql.append(" AND cal.id NOT IN (:excludedCalendarIds)");
    }
    jpql.append(" ORDER BY ev.startDate DESC");

    TypedQuery<Tuple> query = getEntityManager().createQuery(jpql.toString(), Tuple.class);
    query.setParameter("start", startDate);
    query.setParameter("status", EventStatus.CONFIRMED);
    if (endDate != null) {
      query.setParameter("end", endDate);
    }
    if (filterOwners) {
      query.setParameter("ownerIds", ownerIds);
    }
    if (excludeCalendars) {
      query.setParameter("excludedCalendarIds", excludedCalendarIds);
    }
    if (includeCalendars) {
      query.setParameter("calendarIds", calendarIds);
    }
    if (filterAttendees) {
      query.setParameter("attendeeIds", attendeeIds);
      if (filterResponses) {
        query.setParameter("responseTypes", responseTypes);
      }
    }
    if (limit > 0) {
      query.setMaxResults(limit);
    }
    List<Tuple> resultList = query.getResultList();
    return resultList == null ? Collections.emptyList()
                              : resultList.stream().map(tuple -> tuple.get(0, Long.class)).collect(Collectors.toList());
  }

  /**
   * The calendars holding pending events of a user, each with the number of
   * these events: confirmed events not ended, waiting for the answer of the
   * user or of one of their spaces, that the user has not answered themselves.
   * The calendars are those of the events, whoever owns them: the caller chooses
   * which of them count.
   *
   * @param userIdentityId identity identifier of the user
   * @param attendeeIds identity identifiers of the user and of their spaces
   * @param fromDate events ended at this date are not pending
   * @return one item per calendar, possibly none
   */
  public List<PendingEventCalendar> getPendingEventCalendars(Long userIdentityId, List<Long> attendeeIds, Date fromDate) {
    TypedQuery<Tuple> query = getEntityManager().createNamedQuery("AgendaEvent.getPendingEventCalendars", Tuple.class);
    query.setParameter("status", EventStatus.CONFIRMED);
    query.setParameter("response", EventAttendeeResponse.NEEDS_ACTION);
    query.setParameter("userIdentityId", userIdentityId);
    query.setParameter("attendeeIds", attendeeIds);
    query.setParameter("date", fromDate);
    return query.getResultList()
                .stream()
                .map(tuple -> new PendingEventCalendar(tuple.get(0, Long.class),
                                                       tuple.get(1, Long.class),
                                                       tuple.get(2, Boolean.class),
                                                       tuple.get(3, Long.class),
                                                       tuple.get(4, Number.class).intValue() == 1))
                .toList();
  }

  /**
   * The calendars, among the given ones, which hold an event the user is an
   * attendee of, whatever its date, its status and the answer.
   *
   * @param userIdentityId identity identifier of the user
   * @param calendarIds identifiers of the calendars to look in, not empty
   * @return the calendar identifiers, possibly empty
   */
  public List<Long> getAttendedCalendarIds(Long userIdentityId, List<Long> calendarIds) {
    TypedQuery<Long> query = getEntityManager().createNamedQuery("AgendaEvent.getAttendedCalendarIds", Long.class);
    query.setParameter("userIdentityId", userIdentityId);
    query.setParameter("calendarIds", calendarIds);
    return query.getResultList();
  }

  public List<Long> getPendingEventIds(Long userIdentityId,
                                       List<Long> attendeeIds,
                                       List<Long> calenderIds,
                                       Date fromDate,
                                       int offset,
                                       int limit) {
    TypedQuery<Tuple> query = getEntityManager().createNamedQuery("AgendaEvent.getPendingEventIds", Tuple.class);
    query.setParameter("status", EventStatus.CONFIRMED);
    query.setParameter("response", EventAttendeeResponse.NEEDS_ACTION);
    query.setParameter("userIdentityId", userIdentityId);
    query.setParameter("attendeeIds", attendeeIds);
    query.setParameter("calenderIds", calenderIds);
    query.setParameter("date", fromDate);
    if (offset >= 0) {
      query.setFirstResult(offset);
    } else {
      query.setFirstResult(0);
    }
    if (limit > 0) {
      query.setMaxResults(limit);
    } else {
      query.setMaxResults(DEFAULT_LIMIT);
    }
    List<Tuple> resultList = query.getResultList();
    return resultList == null ? Collections.emptyList()
                              : resultList.stream().map(tuple -> tuple.get(0, Long.class)).collect(Collectors.toList());
  }

  public List<Long> getPendingEventIdsByOwnerIds(Long userIdentityId,
                                                 List<Long> ownerIds,
                                                 List<Long> attendeeIds,
                                                 Date fromDate,
                                                 int offset,
                                                 int limit) {
    TypedQuery<Tuple> query = getEntityManager().createNamedQuery("AgendaEvent.getPendingEventIdsByOwnerIds", Tuple.class);
    query.setParameter("status", EventStatus.CONFIRMED);
    query.setParameter("response", EventAttendeeResponse.NEEDS_ACTION);
    query.setParameter("userIdentityId", userIdentityId);
    query.setParameter("attendeeIds", attendeeIds);
    query.setParameter("ownerIds", ownerIds);
    query.setParameter("date", fromDate);
    if (offset >= 0) {
      query.setFirstResult(offset);
    } else {
      query.setFirstResult(0);
    }
    if (limit > 0) {
      query.setMaxResults(limit);
    } else {
      query.setMaxResults(DEFAULT_LIMIT);
    }
    List<Tuple> resultList = query.getResultList();
    return resultList == null ? Collections.emptyList()
                              : resultList.stream().map(tuple -> tuple.get(0, Long.class)).collect(Collectors.toList());
  }

  public long countPendingEventsByOwnerIds(Long userIdentityId,
                                           List<Long> ownerIds,
                                           List<Long> attendeeIds,
                                           Date fromDate) {
    TypedQuery<Long> query = getEntityManager().createNamedQuery("AgendaEvent.countPendingEventsByOwnerIds", Long.class);
    query.setParameter("status", EventStatus.CONFIRMED);
    query.setParameter("response", EventAttendeeResponse.NEEDS_ACTION);
    query.setParameter("userIdentityId", userIdentityId);
    query.setParameter("attendeeIds", attendeeIds);
    query.setParameter("ownerIds", ownerIds);
    query.setParameter("date", fromDate);
    try {
      Long count = query.getSingleResult();
      return count == null ? 0l : count.longValue();
    } catch (NoResultException e) {
      return 0l;
    }
  }

  public List<Long> getEventDatePollIds(Long userIdentityId,
                                        List<Long> attendeeIds,
                                        Date fromDate,
                                        int offset,
                                        int limit) {
    TypedQuery<Tuple> query = getEntityManager().createNamedQuery("AgendaEvent.getPendingDatePollIds", Tuple.class);
    query.setParameter("status", EventStatus.TENTATIVE);
    query.setParameter("attendeeIds", attendeeIds);
    query.setParameter("userIdentityId", userIdentityId);
    query.setParameter("date", fromDate);
    if (offset >= 0) {
      query.setFirstResult(offset);
    } else {
      query.setFirstResult(0);
    }
    if (limit > 0) {
      query.setMaxResults(limit);
    } else {
      query.setMaxResults(DEFAULT_LIMIT);
    }
    List<Tuple> resultList = query.getResultList();
    return resultList == null ? Collections.emptyList()
                              : resultList.stream().map(tuple -> tuple.get(0, Long.class)).collect(Collectors.toList());
  }

  public List<Long> getEventDatePollIds(Long userIdentityId,
                                        List<Long> attendeeIds,
                                        Date start,
                                        Date end) {
    TypedQuery<Tuple> query = getEntityManager().createNamedQuery("AgendaEvent.getDatePollIdsByDates", Tuple.class);
    query.setParameter("status", EventStatus.TENTATIVE);
    query.setParameter("attendeeIds", attendeeIds);
    query.setParameter("start", start);
    query.setParameter("end", end);
    List<Tuple> resultList = query.getResultList();
    return resultList == null ? Collections.emptyList()
                              : resultList.stream().map(tuple -> tuple.get(0, Long.class)).collect(Collectors.toList());
  }

  public Long countEventDatePolls(List<Long> attendeeIds,
                                  Date fromDate) {
    TypedQuery<Long> query = getEntityManager().createNamedQuery("AgendaEvent.countPendingDatePoll", Long.class);
    query.setParameter("status", EventStatus.TENTATIVE);
    query.setParameter("attendeeIds", attendeeIds);
    query.setParameter("date", fromDate);
    try {
      Long count = query.getSingleResult();
      return count == null ? 0l : count.longValue();
    } catch (NoResultException e) {
      return 0l;
    }
  }

  public List<Long> getEventDatePollIdsByOwnerIds(Long userIdentityId,
                                                  List<Long> ownerIds,
                                                  List<Long> attendeeIds,
                                                  Date fromDate,
                                                  int offset,
                                                  int limit) {
    TypedQuery<Tuple> query = getEntityManager().createNamedQuery("AgendaEvent.getPendingDatePollIdsByOwnerIds", Tuple.class);
    query.setParameter("status", EventStatus.TENTATIVE);
    query.setParameter("attendeeIds", attendeeIds);
    query.setParameter("ownerIds", ownerIds);
    query.setParameter("date", fromDate);
    query.setParameter("userIdentityId", userIdentityId);
    if (offset >= 0) {
      query.setFirstResult(offset);
    } else {
      query.setFirstResult(0);
    }
    if (limit > 0) {
      query.setMaxResults(limit);
    } else {
      query.setMaxResults(DEFAULT_LIMIT);
    }
    List<Tuple> resultList = query.getResultList();
    return resultList == null ? Collections.emptyList()
                              : resultList.stream().map(tuple -> tuple.get(0, Long.class)).collect(Collectors.toList());
  }

  public List<Long> getEventDatePollIdsByOwnerIds(Long userIdentityId,
                                                  List<Long> ownerIds,
                                                  List<Long> attendeeIds,
                                                  Date start,
                                                  Date end) {
    TypedQuery<Tuple> query = getEntityManager().createNamedQuery("AgendaEvent.getDatePollIdsByOwnerIdsAndDates", Tuple.class);
    query.setParameter("status", EventStatus.TENTATIVE);
    query.setParameter("attendeeIds", attendeeIds);
    query.setParameter("ownerIds", ownerIds);
    query.setParameter("start", start);
    query.setParameter("end", end);
    List<Tuple> resultList = query.getResultList();
    return resultList == null ? Collections.emptyList()
                              : resultList.stream().map(tuple -> tuple.get(0, Long.class)).collect(Collectors.toList());
  }

  public Long countEventDatePollsByOwnerIds(List<Long> ownerIds,
                                            List<Long> attendeeIds,
                                            Date fromDate) {
    TypedQuery<Long> query = getEntityManager().createNamedQuery("AgendaEvent.countPendingDatePollByOwnerIds", Long.class);
    query.setParameter("status", EventStatus.TENTATIVE);
    query.setParameter("attendeeIds", attendeeIds);
    query.setParameter("ownerIds", ownerIds);
    query.setParameter("date", fromDate);
    try {
      Long count = query.getSingleResult();
      return count == null ? 0l : count.longValue();
    } catch (NoResultException e) {
      return 0l;
    }
  }

  public List<EventEntity> getParentRecurrentEventIds(Date startDate, Date endDate) {
    TypedQuery<EventEntity> query = getEntityManager().createNamedQuery("AgendaEvent.getParentRecurrentEventIds",
                                                                        EventEntity.class);
    query.setParameter("start", startDate);
    query.setParameter("end", endDate);
    query.setParameter("status", EventStatus.CONFIRMED);
    List<EventEntity> resultList = query.getResultList();
    return resultList == null ? Collections.emptyList()
                              : resultList;
  }

  public List<Long> getExceptionalOccurenceIdsByPeriod(long parentRecurrentEventId, Date startDate, Date endDate) {
    TypedQuery<Long> query = getEntityManager().createNamedQuery("AgendaEvent.getExceptionalOccurenceIdsByPeriod", Long.class);
    query.setParameter("parentEventId", parentRecurrentEventId);
    query.setParameter("start", startDate);
    query.setParameter("end", endDate);
    List<Long> resultList = query.getResultList();
    return resultList == null ? Collections.emptyList() : resultList;
  }

  public List<Long> getExceptionalOccurenceIds(long parentRecurrentEventId) {
    TypedQuery<Tuple> query = getEntityManager().createNamedQuery("AgendaEvent.getExceptionalOccurenceIds", Tuple.class);
    query.setParameter("parentEventId", parentRecurrentEventId);
    List<Tuple> resultList = query.getResultList();
    return resultList == null ? Collections.emptyList()
                              : resultList.stream().map(tuple -> tuple.get(0, Long.class)).collect(Collectors.toList());
  }

  /**
   * Detaches every entity the thread's persistence context holds, after writing
   * out what a running transaction has not flushed yet, so the next reads and
   * deletes start from what the database holds. A bulk delete, as the attendee
   * and reminder ones are, leaves the entities it removes managed: once an
   * event was saved in the same context (agenda's reminder listener
   * materialising a series' next days, say), deleting it fails at the flush on
   * its attendee rows still referencing it. Nothing is lost: outside a
   * transaction every write was already committed, and inside one it is
   * flushed first. A caller that keeps a managed entity and uses it afterwards
   * must reload it.
   */
  public void detachAll() {
    EntityManager entityManager = getEntityManager();
    if (entityManager.getTransaction().isActive()) {
      entityManager.flush();
    }
    entityManager.clear();
  }

  /**
   * Reads the exceptional occurrences of a recurrent event in one statement,
   * ordered by start date, with their recurrence fetched.
   *
   * @param parentRecurrentEventId a parent recurrent event technical
   *          identifier
   * @return {@link List} of its exceptional occurrence rows
   */
  public List<EventEntity> getExceptionalOccurences(long parentRecurrentEventId) {
    TypedQuery<EventEntity> query = getEntityManager().createNamedQuery("AgendaEvent.getExceptionalOccurences",
                                                                        EventEntity.class);
    query.setParameter("parentEventId", parentRecurrentEventId);
    List<EventEntity> resultList = query.getResultList();
    return resultList == null ? Collections.emptyList() : resultList;
  }

  /**
   * Locks an event row with a pessimistic write lock ({@code SELECT … FOR
   * UPDATE}), held until the current transaction ends. It requires an active
   * transaction, and every lock of the transaction must come before its first
   * plain read: on MySQL and MariaDB, a plain read fixes the snapshot the
   * following reads see. So it reads the row's identifier only, and loads no
   * entity whose eager associations would be read right after it.
   * <p>
   * No lock timeout is set: a transaction asking for a locked row, on a
   * request thread or in the {@code @Asynchronous}
   * {@code ContentAgendaEventSyncListener}, waits until the holder's
   * transaction ends. The holder's decide step is the intended bound: it
   * holds the lock for its own reads and writes, and publishes its broadcasts
   * and notifications after the commit, but for the metadata broadcast social
   * makes while the event's properties are saved. Past it, the database's own
   * limit applies: InnoDB fails the waiting statement after
   * {@code innodb_lock_wait_timeout}, 50 seconds by default; PostgreSQL waits
   * as long as {@code lock_timeout} allows, without limit by default.
   *
   * @param eventId event technical identifier
   * @return whether the row exists, and so is locked
   */
  public boolean lockEvent(long eventId) {
    TypedQuery<Long> query = getEntityManager().createNamedQuery("AgendaEvent.lockEvent", Long.class);
    query.setParameter(EVENT_ID_PARAMETER, eventId);
    query.setLockMode(LockModeType.PESSIMISTIC_WRITE);
    List<Long> resultList = query.getResultList();
    return resultList != null && !resultList.isEmpty();
  }

  /**
   * Reads when an event row's pool was marked as having reached its capacity,
   * as the database holds it, not as an entity of the persistence context
   * holds it. The changes of the persistence context are written first: on
   * MySQL and MariaDB, whose plain reads see the snapshot of the
   * transaction's first read, a row this transaction has updated is read
   * with the mark last committed.
   *
   * @param eventId event technical identifier
   * @return the instant, or null when the row is not marked or does not exist
   */
  public Date getCapacityReachedDate(long eventId) {
    TypedQuery<Date> query = getEntityManager().createNamedQuery("AgendaEvent.getCapacityReachedDate", Date.class);
    query.setParameter(EVENT_ID_PARAMETER, eventId);
    query.setFlushMode(FlushModeType.AUTO);
    List<Date> resultList = query.getResultList();
    return resultList.isEmpty() ? null : resultList.get(0);
  }

  /**
   * Writes when an event row's pool was marked as having reached its
   * capacity, and nothing else of the row: the one update of a column a save
   * of the whole row leaves as it is. It requires an active transaction: the
   * mark is written under the event lock a decide step holds, never in a
   * transaction of its own.
   *
   * @param eventId event technical identifier
   * @param capacityReachedDate the instant, or null to clear the mark
   */
  public void saveCapacityReachedDate(long eventId, Date capacityReachedDate) {
    Query query = getEntityManager().createNamedQuery("AgendaEvent.saveCapacityReachedDate");
    query.setParameter(EVENT_ID_PARAMETER, eventId);
    query.setParameter("capacityReachedDate", capacityReachedDate);
    query.executeUpdate();
  }

  /**
   * Writes the pending changes of the thread's persistence context, then
   * detaches every entity it holds, so that the next read loads its rows
   * afresh.
   */
  public void flushAndClear() {
    EntityManager entityManager = getEntityManager();
    entityManager.flush();
    entityManager.clear();
  }

  public void deleteExceptionalOccurences(long parentRecurrentEventId) {
    List<Long> result = getExceptionalOccurenceIds(parentRecurrentEventId);
    for (Long id : result) {
      deleteEvent(id);
    }
  }

  private List<Long> getChildEvents(long eventId) {
    TypedQuery<Long> query = getEntityManager().createNamedQuery("AgendaEvent.getChildEvents", Long.class);
    query.setParameter("parentEventId", eventId);
    List<Long> resultList = query.getResultList();
    return resultList == null ? Collections.emptyList() : resultList;
  }

  private List<Long> getCalendarEventIds(long calendarId) {
    TypedQuery<Long> query = getEntityManager().createNamedQuery("AgendaEvent.getCalendarEventIds", Long.class);
    query.setParameter("calendarId", calendarId);
    List<Long> resultList = query.getResultList();
    return resultList == null ? Collections.emptyList() : resultList;
  }

  private void verifyLimit(Date endDate, int limit) {
    if (limit <= 0 && endDate == null) {
      throw new IllegalStateException("Limit of events to retrieve is missing, whether us endDate or limit parameters");
    }
  }

}
