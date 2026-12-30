package org.exoplatform.agenda.storage;

import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.apache.commons.collections.CollectionUtils;

import org.exoplatform.agenda.constant.EventAttendeeResponse;
import org.exoplatform.agenda.dao.EventAttendeeDAO;
import org.exoplatform.agenda.dao.EventDAO;
import org.exoplatform.agenda.entity.EventAttendeeEntity;
import org.exoplatform.agenda.entity.EventEntity;
import org.exoplatform.agenda.model.EventAttendee;
import org.exoplatform.agenda.model.EventAttendeeList;
import org.exoplatform.agenda.util.AgendaDateUtils;
import org.exoplatform.agenda.util.EntityMapper;
import org.exoplatform.agenda.util.Utils;
import org.exoplatform.services.listener.ListenerService;

public class AgendaEventAttendeeStorage {

  private EventDAO         eventDAO;

  private EventAttendeeDAO eventAttendeeDAO;

  private ListenerService  listenerService;

  public AgendaEventAttendeeStorage(EventDAO eventDAO,
                                    EventAttendeeDAO eventAttendeeDAO,
                                    ListenerService listenerService) {
    this.eventDAO = eventDAO;
    this.eventAttendeeDAO = eventAttendeeDAO;
    this.listenerService = listenerService;
  }

  public void saveEventAttendee(EventAttendee eventAttendee, long eventId) {
    EventAttendeeEntity eventAttendeeEntity = EntityMapper.toEntity(eventAttendee);
    EventEntity eventEntity = eventDAO.find(eventId);
    eventAttendeeEntity.setEvent(eventEntity);
    long eventAttendeeId = eventAttendee.getId();
    if (eventAttendeeId > 0) {
      eventAttendeeDAO.update(eventAttendeeEntity);

      Utils.broadcastEvent(listenerService,
                           "exo.agenda.event.attendee.updated",
                           eventAttendeeEntity.getEvent().getId(),
                           eventAttendeeId);
    } else {
      eventAttendeeEntity.setId(null);
      eventAttendeeEntity = eventAttendeeDAO.create(eventAttendeeEntity);
      eventAttendeeId = eventAttendeeEntity.getId();

      eventAttendee.setId(eventAttendeeId);

      Utils.broadcastEvent(listenerService,
                           "exo.agenda.event.attendee.created",
                           eventAttendeeEntity.getEvent().getId(),
                           eventAttendeeId);
    }
  }

  public EventAttendeeList getEventAttendees(long eventId) {
    List<EventAttendeeEntity> eventAttendeeEntities = eventAttendeeDAO.getEventAttendees(eventId);
    return fromAttendeeEntities(eventId, eventAttendeeEntities);
  }

  public EventAttendeeList getEventAttendees(long eventId, EventAttendeeResponse... responses) {
    List<EventAttendeeEntity> eventAttendeeEntities = eventAttendeeDAO.getEventAttendeesByResponses(eventId, responses);
    return fromAttendeeEntities(eventId, eventAttendeeEntities);
  }

  public EventAttendeeList getEventAttendees(long eventId, long identityId) {
    List<EventAttendeeEntity> eventAttendeeEntities = eventAttendeeDAO.getEventAttendees(eventId, identityId);
    return fromAttendeeEntities(eventId, eventAttendeeEntities);
  }

  /**
   * Reads the attendees of several events, in one statement per 1,000 events.
   *
   * @param eventIds event identifiers
   * @return one entry per requested event, an empty list for an event with no
   *         attendee; no statement is sent for no identifier
   */
  public Map<Long, EventAttendeeList> getEventAttendeesByEventIds(Collection<Long> eventIds) {
    Map<Long, EventAttendeeList> result = new HashMap<>();
    if (CollectionUtils.isEmpty(eventIds)) {
      return result;
    }
    Map<Long, List<EventAttendeeEntity>> entities =
                                                  Utils.readBySlices(eventIds,
                                                                     eventAttendeeDAO::getEventAttendeesByEventIds)
                                                                  .stream()
                                                                  .collect(Collectors.groupingBy(entity -> entity.getEvent()
                                                                                                                 .getId()));
    eventIds.forEach(eventId -> result.put(eventId, fromAttendeeEntities(eventId, entities.get(eventId))));
    return result;
  }

  /**
   * Reads the rows of an event that have one of the given answers, for a seat
   * decision: fresh models built from scalar values, never entities of the
   * persistence context.
   *
   * @param eventId event identifier
   * @param responses the answers to read
   * @return the rows, in no particular order
   */
  public List<EventAttendee> getSeatRows(long eventId, EventAttendeeResponse... responses) {
    return fromSeatRows(eventId, eventAttendeeDAO.getSeatRows(eventId, responses));
  }

  /**
   * Reads the waiting rows of an event in promotion order: earliest answer
   * date first, then lowest id.
   *
   * @param eventId event identifier
   * @return the waiting rows, in that order
   */
  public List<EventAttendee> getWaitingAttendees(long eventId) {
    return fromSeatRows(eventId, eventAttendeeDAO.getWaitingAttendees(eventId));
  }

  public void removeEventAttendee(long eventAttendeeId) {
    EventAttendeeEntity eventAttendeeEntity = eventAttendeeDAO.find(eventAttendeeId);
    if (eventAttendeeEntity != null) {
      eventAttendeeDAO.delete(eventAttendeeEntity);

      Utils.broadcastEvent(listenerService,
                           "exo.agenda.event.attendee.deleted",
                           eventAttendeeEntity.getEvent().getId(),
                           eventAttendeeId);
    }
  }

  private List<EventAttendee> fromSeatRows(long eventId, List<Object[]> rows) {
    return rows.stream()
               .map(row -> new EventAttendee((Long) row[0],
                                             eventId,
                                             (Long) row[1],
                                             AgendaDateUtils.fromDate((Date) row[2]),
                                             AgendaDateUtils.fromDate((Date) row[3]),
                                             (EventAttendeeResponse) row[4],
                                             AgendaDateUtils.fromDate((Date) row[5])))
               .collect(Collectors.toList());
  }

  private EventAttendeeList fromAttendeeEntities(long eventId, List<EventAttendeeEntity> eventAttendeeEntities) {
    if (CollectionUtils.isEmpty(eventAttendeeEntities)) {
      return EventAttendeeList.EMPTY_ATTENDEE_LIST;
    } else {
      List<EventAttendee> attendees = eventAttendeeEntities.stream()
                                                           .map(eventAttendeeEntity -> EntityMapper.fromEntity(eventAttendeeEntity,
                                                                                                               eventId))
                                                           .collect(Collectors.toList());
      return new EventAttendeeList(attendees);
    }
  }

}
