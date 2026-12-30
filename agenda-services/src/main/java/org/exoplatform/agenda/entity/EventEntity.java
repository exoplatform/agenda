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
package org.exoplatform.agenda.entity;

import java.io.Serializable;
import java.util.Date;
import java.util.List;

import org.exoplatform.agenda.constant.EventAvailability;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.constant.EventVisibility;

import io.meeds.common.persistence.PortableSequence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.NamedQuery;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

@Entity(name = "AgendaEvent")
@Table(name = "EXO_AGENDA_EVENT")
@NamedQuery(
    name = "AgendaEvent.deleteCalendarEvents",
    query = "DELETE FROM AgendaEvent ev WHERE ev.calendar.id = :calendarId"
)
@NamedQuery(
    name = "AgendaEvent.getCalendarEventIds",
    query = "SELECT ev.id FROM AgendaEvent ev WHERE ev.calendar.id = :calendarId"
)
@NamedQuery(
    name = "AgendaEvent.getExceptionalOccurenceIdsByPeriod",
    query = "SELECT ev.id FROM AgendaEvent ev"
        + " WHERE ev.parent.id = :parentEventId"
        + " AND ev.occurrenceId <= :end"
        + " AND ev.occurrenceId >= :start"
)
@NamedQuery(
    name = "AgendaEvent.getExceptionalOccurenceIds",
    query = "SELECT ev.id, ev.startDate FROM AgendaEvent ev"
        + " WHERE ev.parent.id = :parentEventId"
        + " AND ev.occurrenceId IS NOT NULL"
        + " ORDER BY ev.startDate ASC"
)
@NamedQuery(
    name = "AgendaEvent.getExceptionalOccurences",
    query = "SELECT ev FROM AgendaEvent ev"
        + " LEFT JOIN FETCH ev.recurrence"
        + " WHERE ev.parent.id = :parentEventId"
        + " AND ev.occurrenceId IS NOT NULL"
        + " ORDER BY ev.startDate ASC"
)
@NamedQuery(
    name = "AgendaEvent.lockEvent",
    query = "SELECT ev.id FROM AgendaEvent ev"
        + " WHERE ev.id = :eventId"
)
@NamedQuery(
    name = "AgendaEvent.getCapacityReachedDate",
    query = "SELECT ev.capacityReachedDate FROM AgendaEvent ev"
        + " WHERE ev.id = :eventId"
)
@NamedQuery(
    name = "AgendaEvent.saveCapacityReachedDate",
    query = "UPDATE AgendaEvent ev SET ev.capacityReachedDate = :capacityReachedDate"
        + " WHERE ev.id = :eventId"
)
@NamedQuery(
    name = "AgendaEvent.getChildEvents",
    query = "SELECT ev.id FROM AgendaEvent ev"
        + " WHERE ev.parent.id = :parentEventId"
)
@NamedQuery(
    name = "AgendaEvent.getParentRecurrentEventIds",
    query = "SELECT ev FROM AgendaEvent ev"
        + " WHERE ev.status = :status"
        + " AND ev.recurrence.id > 0"
        + " AND ev.occurrenceId IS NULL"
        + " AND ev.startDate < :end"
        + " AND (ev.endDate IS NULL OR ev.endDate >= :start)"
)
@NamedQuery(
    name = "AgendaEvent.getPendingEventIds",
    query = "SELECT DISTINCT(ev.id), ev.updatedDate FROM AgendaEvent ev"
        + " INNER JOIN ev.attendees att"
        + " INNER JOIN ev.calendar cal"
        + " WHERE ev.status = :status"
        + " AND (ev.endDate IS NULL OR ev.endDate > :date)"
        + " AND ("
        + "   ev.occurrencePeriodChanged = TRUE"
        + "   OR ev.parent IS NULL"
        + " )"
        + " AND att.identityId IN (:attendeeIds)"
        + " AND att.response = :response"
        + " AND cal.id IN (:calenderIds)"
        + " AND NOT EXISTS("
        + "   SELECT att2.id FROM AgendaEventAttendee att2"
        + "   WHERE att2.event.id = ev.id"
        + "         AND att2.identityId = :userIdentityId"
        + "         AND att2.response != :response"
        + " )"
        + " ORDER BY ev.updatedDate DESC"
)
// The pending events of a user counted by calendar, in the conditions of
// getPendingEventIds: those waiting for the answer of the user or of one of
// their spaces (:attendeeIds) and not answered by the user. The last column is 1
// when the user is themselves invited to one of them. The join on the user's
// answered rows, kept when it finds none, leaves the answered events out: the
// identity, never null in a row and set by the join condition, tells that none
// was found, which lets PostgreSQL plan an anti join. The service chooses which
// of these calendars count.
@NamedQuery(
    name = "AgendaEvent.getPendingEventCalendars",
    query = "SELECT cal.id, cal.ownerId, cal.isSubscription, COUNT(DISTINCT ev.id),"
        + " MAX(CASE WHEN att.identityId = :userIdentityId THEN 1 ELSE 0 END)"
        + " FROM AgendaEvent ev"
        + " INNER JOIN ev.attendees att"
        + " INNER JOIN ev.calendar cal"
        + " LEFT JOIN ev.attendees att2 ON att2.identityId = :userIdentityId AND att2.response != :response"
        + " WHERE ev.status = :status"
        + " AND (ev.endDate IS NULL OR ev.endDate > :date)"
        + " AND ("
        + "   ev.occurrencePeriodChanged = TRUE"
        + "   OR ev.parent IS NULL"
        + " )"
        + " AND att.identityId IN (:attendeeIds)"
        + " AND att.response = :response"
        + " AND att2.identityId IS NULL"
        + " GROUP BY cal.id, cal.ownerId, cal.isSubscription"
)
// Of the given calendars, those holding an event the user is an attendee of
@NamedQuery(
    name = "AgendaEvent.getAttendedCalendarIds",
    query = "SELECT DISTINCT ev.calendar.id FROM AgendaEvent ev"
        + " INNER JOIN ev.attendees att"
        + " WHERE att.identityId = :userIdentityId"
        + " AND ev.calendar.id IN (:calendarIds)"
)
@NamedQuery(
    name = "AgendaEvent.countPendingEventsByOwnerIds",
    query = "SELECT count(DISTINCT ev.id) FROM AgendaEvent ev"
        + " INNER JOIN ev.attendees att"
        + " INNER JOIN ev.calendar cal"
        + " WHERE ev.status = :status"
        + " AND (ev.endDate IS NULL OR ev.endDate > :date)"
        + " AND ("
        + "   ev.occurrencePeriodChanged = TRUE"
        + "   OR ev.parent IS NULL"
        + " )"
        + " AND cal.ownerId IN (:ownerIds)"
        + " AND att.identityId IN (:attendeeIds)"
        + " AND att.response = :response"
        + " AND NOT EXISTS("
        + "   SELECT att2.id FROM AgendaEventAttendee att2"
        + "   WHERE att2.event.id = ev.id"
        + "         AND att2.identityId = :userIdentityId"
        + "         AND att2.response != :response"
        + " )"
)
@NamedQuery(
    name = "AgendaEvent.getPendingEventIdsByOwnerIds",
    query = "SELECT DISTINCT(ev.id), ev.updatedDate FROM AgendaEvent ev"
        + " INNER JOIN ev.attendees att"
        + " INNER JOIN ev.calendar cal"
        + " WHERE ev.status = :status"
        + " AND (ev.endDate IS NULL OR ev.endDate > :date)"
        + " AND ("
        + "   ev.occurrencePeriodChanged = TRUE"
        + "   OR ev.parent IS NULL"
        + " )"
        + " AND cal.ownerId IN (:ownerIds)"
        + " AND att.identityId IN (:attendeeIds)"
        + " AND att.response = :response"
        + " AND NOT EXISTS("
        + "   SELECT att2.id FROM AgendaEventAttendee att2"
        + "   WHERE att2.event.id = ev.id"
        + "         AND att2.identityId = :userIdentityId"
        + "         AND att2.response != :response"
        + " )"
        + " ORDER BY ev.updatedDate DESC"
)
@NamedQuery(
    name = "AgendaEvent.getPendingDatePollIds",
    query = "SELECT DISTINCT(ev.id), ev.updatedDate FROM AgendaEvent ev"
        + " INNER JOIN ev.attendees att"
        + " WHERE ev.status = :status"
        + " AND (ev.endDate IS NULL OR ev.endDate > :date OR ev.creatorId = :userIdentityId)"
        + " AND att.identityId IN (:attendeeIds)"
        + " ORDER BY ev.updatedDate DESC"
)
@NamedQuery(
    name = "AgendaEvent.getDatePollIdsByDates",
    query = "SELECT DISTINCT(ev.id), ev.updatedDate FROM AgendaEvent ev"
        + " INNER JOIN ev.attendees att"
        + " WHERE ev.status = :status"
        + " AND (ev.endDate IS NULL OR ev.endDate > :start)"
        + " AND (ev.startDate < :end)"
        + " AND att.identityId IN (:attendeeIds)"
        + " ORDER BY ev.updatedDate DESC"
)
@NamedQuery(
    name = "AgendaEvent.countPendingDatePoll",
    query = "SELECT count(DISTINCT ev.id) FROM AgendaEvent ev"
        + " INNER JOIN ev.attendees att"
        + " WHERE ev.status = :status"
        + " AND (ev.endDate IS NULL OR ev.endDate > :date)"
        + " AND att.identityId IN (:attendeeIds)"
)
@NamedQuery(
    name = "AgendaEvent.getDatePollIdsByOwnerIdsAndDates",
    query = "SELECT DISTINCT(ev.id), ev.updatedDate FROM AgendaEvent ev"
        + " INNER JOIN ev.attendees att"
        + " INNER JOIN ev.calendar cal"
        + " WHERE ev.status = :status"
        + " AND (ev.endDate IS NULL OR ev.endDate > :start)"
        + " AND (ev.startDate < :end)"
        + " AND att.identityId IN (:attendeeIds)"
        + " AND cal.ownerId IN (:ownerIds)"
        + " ORDER BY ev.updatedDate DESC"
)
@NamedQuery(
    name = "AgendaEvent.getPendingDatePollIdsByOwnerIds",
    query = "SELECT DISTINCT(ev.id), ev.updatedDate FROM AgendaEvent ev"
        + " INNER JOIN ev.attendees att"
        + " INNER JOIN ev.calendar cal"
        + " WHERE ev.status = :status"
        + " AND (ev.endDate IS NULL OR ev.endDate > :date OR ev.creatorId = :userIdentityId)"
        + " AND att.identityId IN (:attendeeIds)"
        + " AND cal.ownerId IN (:ownerIds)"
        + " ORDER BY ev.updatedDate DESC"
)
@NamedQuery(
    name = "AgendaEvent.countPendingDatePollByOwnerIds",
    query = "SELECT count(DISTINCT ev.id) FROM AgendaEvent ev"
        + " INNER JOIN ev.attendees att"
        + " INNER JOIN ev.calendar cal"
        + " WHERE ev.status = :status"
        + " AND (ev.endDate IS NULL OR ev.endDate > :date)"
        + " AND att.identityId IN (:attendeeIds)"
        + " AND cal.ownerId IN (:ownerIds)"
)
@NamedQuery(
    name = "AgendaEvent.moveCalendarEvents",
    query = "UPDATE AgendaEvent ev SET ev.calendar = :calendar WHERE ev.calendar.id = :calendarId"
)
public class EventEntity implements Serializable {

  private static final long         serialVersionUID = -597472315530960636L;

  @Id
  @PortableSequence(name = "SEQ_AGENDA_EVENT_ID")
  @Column(name = "EVENT_ID")
  private Long                      id;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "PARENT_EVENT_ID", referencedColumnName = "EVENT_ID")
  private EventEntity               parent;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "CALENDAR_ID", referencedColumnName = "CALENDAR_ID")
  private CalendarEntity            calendar;

  @OneToMany(mappedBy = "event", fetch = FetchType.LAZY)
  private List<EventAttendeeEntity> attendees;

  @OneToOne(mappedBy = "event", fetch = FetchType.EAGER)
  private EventRecurrenceEntity     recurrence;

  @Column(name = "OCCURRENCE_ID")
  private Date                      occurrenceId;

  @Column(name = "CREATOR_ID", nullable = false)
  private long                      creatorId;

  @Column(name = "MODIFIER_ID", nullable = false)
  private long                      modifierId;

  @Column(name = "TIMEZONE_ID")
  private String                    timeZoneId;

  @Column(name = "CREATED_DATE", nullable = false)
  private Date                      createdDate;

  @Column(name = "UPDATED_DATE")
  private Date                      updatedDate;

  @Column(name = "ALL_DAY")
  private boolean                   allDay;

  @Column(name = "START_DATE")
  private Date                      startDate;

  @Column(name = "END_DATE")
  private Date                      endDate;

  @Column(name = "SUMMARY")
  private String                    summary;

  @Column(name = "DESCRIPTION")
  private String                    description;

  @Column(name = "LOCATION")
  private String                    location;

  @Column(name = "COLOR")
  private String                    color;

  @Column(name = "AVAILABILITY", nullable = false)
  private EventAvailability         availability;

  /**
   * Whether the event's content may be published outside eXo (EXO-90322).
   * Stored by ordinal, as AVAILABILITY is: the column is a SMALLINT the
   * changeset backfills with 0, which is {@link EventVisibility#DEFAULT}.
   * <p>
   * Nullable, unlike AVAILABILITY next to it. Not because the DDL says so —
   * AVAILABILITY's column carries no NOT NULL either and is still declared
   * {@code nullable = false}, so the two do not have to agree — but because of
   * what declaring it would do: Hibernate checks {@code nullable = false}
   * itself at insert time and throws {@code PropertyValueException}, so every
   * writer that reaches the DAO without going through
   * {@code AgendaEventServiceImpl} — which is where the defaulting lives —
   * would fail. Such writers exist: {@code EventDAOTest} is one, and it failed
   * on the first run of this delivery.
   * <p>
   * A null that slips past anyway reads as "not masked", which is what every
   * event did before this field existed. On a privacy flag that is the safe
   * direction: a null cannot accidentally mask, and an event someone marked
   * private is never null.
   */
  @Column(name = "VISIBILITY")
  private EventVisibility           visibility;

  @Column(name = "STATUS", nullable = false)
  private EventStatus               status;

  @Column(name = "OCCURRENCE_PERIOD_CHANGED")
  private boolean                   occurrencePeriodChanged;

  @Column(name = "ALLOW_ATTENDEE_TO_UPDATE", nullable = false)
  private boolean                   allowAttendeeToUpdate;

  @Column(name = "ALLOW_ATTENDEE_TO_INVITE", nullable = false)
  private boolean                   allowAttendeeToInvite;

  /**
   * Open event: anyone who can access the event may answer it without being
   * invited. Each stored row carries its own flag: an exceptional occurrence
   * is cloned from its series and may differ from it (US06).
   */
  @Column(name = "IS_OPEN", nullable = false)
  private boolean                   open;

  /**
   * How many attendees may answer Yes on each date of this row's pool; 0
   * means no limit. Each stored row carries its own, like {@link #open}.
   */
  @Column(name = "CAPACITY", nullable = false)
  private int                       capacity;

  /**
   * When this row's pool was marked as having reached {@link #capacity}, null
   * while it is not marked. Only written when the row is created and by the
   * targeted update {@code AgendaEvent.saveCapacityReachedDate}: a save of the
   * whole row, which reads it without the event's lock, would write back a
   * mark set or cleared meanwhile under that lock.
   */
  @Column(name = "CAPACITY_REACHED_DATE", updatable = false)
  private Date                      capacityReachedDate;

  public Long getId() {
    return id;
  }

  public void setId(Long id) {
    this.id = id;
  }

  public EventEntity getParent() {
    return parent;
  }

  public void setParent(EventEntity parent) {
    this.parent = parent;
  }

  public CalendarEntity getCalendar() {
    return calendar;
  }

  public void setCalendar(CalendarEntity calendar) {
    this.calendar = calendar;
  }

  public EventRecurrenceEntity getRecurrence() {
    return recurrence;
  }

  public void setRecurrence(EventRecurrenceEntity recurrence) {
    this.recurrence = recurrence;
  }

  public Date getOccurrenceId() {
    return occurrenceId;
  }

  public void setOccurrenceId(Date occurrenceId) {
    this.occurrenceId = occurrenceId;
  }

  public long getCreatorId() {
    return creatorId;
  }

  public void setCreatorId(long creatorId) {
    this.creatorId = creatorId;
  }

  public long getModifierId() {
    return modifierId;
  }

  public void setModifierId(long modifierId) {
    this.modifierId = modifierId;
  }

  public Date getCreatedDate() {
    return createdDate;
  }

  public void setCreatedDate(Date createdDate) {
    this.createdDate = createdDate;
  }

  public Date getUpdatedDate() {
    return updatedDate;
  }

  public void setUpdatedDate(Date updatedDate) {
    this.updatedDate = updatedDate;
  }

  public boolean isAllDay() {
    return allDay;
  }

  public void setAllDay(boolean allDay) {
    this.allDay = allDay;
  }

  public String getTimeZoneId() {
    return timeZoneId;
  }

  public void setTimeZoneId(String timeZoneId) {
    this.timeZoneId = timeZoneId;
  }

  public Date getStartDate() {
    return startDate;
  }

  public void setStartDate(Date startDate) {
    this.startDate = startDate;
  }

  public Date getEndDate() {
    return endDate;
  }

  public void setEndDate(Date endDate) {
    this.endDate = endDate;
  }

  public String getSummary() {
    return summary;
  }

  public void setSummary(String summary) {
    this.summary = summary;
  }

  public String getDescription() {
    return description;
  }

  public void setDescription(String description) {
    this.description = description;
  }

  public String getLocation() {
    return location;
  }

  public void setLocation(String location) {
    this.location = location;
  }

  public String getColor() {
    return color;
  }

  public void setColor(String color) {
    this.color = color;
  }

  public EventAvailability getAvailability() {
    return availability;
  }

  public void setAvailability(EventAvailability availability) {
    this.availability = availability;
  }

  /**
   * Returns whether the event's content may be published outside eXo.
   *
   * @return the stored visibility; null for a row written by a path that
   *         bypasses {@code AgendaEventServiceImpl}'s defaulting, which the
   *         column allows on purpose (see the field). A null is read as "not
   *         masked", never as private
   */
  public EventVisibility getVisibility() {
    return visibility;
  }

  /**
   * Sets whether the event's content may be published outside eXo.
   *
   * @param visibility the visibility to store
   */
  public void setVisibility(EventVisibility visibility) {
    this.visibility = visibility;
  }

  public EventStatus getStatus() {
    return status;
  }

  public void setStatus(EventStatus status) {
    this.status = status;
  }

  public boolean isOccurrencePeriodChanged() {
    return occurrencePeriodChanged;
  }

  public void setOccurrencePeriodChanged(boolean occurrencePeriodChanged) {
    this.occurrencePeriodChanged = occurrencePeriodChanged;
  }

  public boolean isAllowAttendeeToUpdate() {
    return allowAttendeeToUpdate;
  }

  public void setAllowAttendeeToUpdate(boolean allowAttendeeToUpdate) {
    this.allowAttendeeToUpdate = allowAttendeeToUpdate;
  }

  public boolean isAllowAttendeeToInvite() {
    return allowAttendeeToInvite;
  }

  public void setAllowAttendeeToInvite(boolean allowAttendeeToInvite) {
    this.allowAttendeeToInvite = allowAttendeeToInvite;
  }

  public boolean isOpen() {
    return open;
  }

  public void setOpen(boolean open) {
    this.open = open;
  }

  public int getCapacity() {
    return capacity;
  }

  public void setCapacity(int capacity) {
    this.capacity = capacity;
  }

  public Date getCapacityReachedDate() {
    return capacityReachedDate;
  }

  public void setCapacityReachedDate(Date capacityReachedDate) {
    this.capacityReachedDate = capacityReachedDate;
  }

}
