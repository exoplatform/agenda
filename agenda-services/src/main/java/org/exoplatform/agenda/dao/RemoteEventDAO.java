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

import java.util.Collection;
import java.util.List;

import jakarta.persistence.*;

import org.exoplatform.agenda.entity.RemoteEventEntity;
import org.exoplatform.commons.api.persistence.ExoTransactional;
import org.exoplatform.commons.persistence.impl.GenericDAOJPAImpl;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;

public class RemoteEventDAO extends GenericDAOJPAImpl<RemoteEventEntity, Long> {

  private static final Log LOG = ExoLogger.getLogger(RemoteEventDAO.class);

  @ExoTransactional
  public void deleteCalendarRemoteEvents(long calendarId) {
    Query deleteEventsQuery = getEntityManager().createNamedQuery("AgendaRemoteEvent.deleteCalendarRemoteEvents");
    deleteEventsQuery.setParameter("calendarId", calendarId);
    deleteEventsQuery.executeUpdate();
  }

  @ExoTransactional
  public void deleteRemoteEvents(long eventId) {
    Query deleteEventsQuery = getEntityManager().createNamedQuery("AgendaRemoteEvent.deleteRemoteEvents");
    deleteEventsQuery.setParameter("eventId", eventId);
    deleteEventsQuery.executeUpdate();
  }

  public RemoteEventEntity findRemoteEvent(long eventId, long identityId) {
    TypedQuery<RemoteEventEntity> query =
                                        getEntityManager().createNamedQuery("AgendaRemoteEvent.findRemoteEventByEventIdAndIdentityId",
                                                                            RemoteEventEntity.class);
    query.setParameter("eventId", eventId);
    query.setParameter("identityId", identityId);
    try {
      return query.getSingleResult();
    } catch (NoResultException e) {// NOSONAR : normal to not log this and not
                                   // rethrow it
      return null;
    } catch (NonUniqueResultException e) {
      LOG.warn("More than one result is returned for remote events for event {} and user {}", eventId, identityId, e);
      return query.getResultList().get(0);
    }
  }

  /**
   * Reads the remote events one user holds for several events in one statement.
   *
   * @param eventIds event identifiers, not empty
   * @param identityId identity identifier of the user
   * @return the rows found, by id
   */
  public List<RemoteEventEntity> findRemoteEventsByEventIds(Collection<Long> eventIds, long identityId) {
    TypedQuery<RemoteEventEntity> query =
                                        getEntityManager().createQuery("SELECT r FROM AgendaRemoteEvent r WHERE r.identityId = :identityId AND r.eventId IN (:eventIds) ORDER BY r.id",
                                                                       RemoteEventEntity.class);
    query.setParameter("eventIds", eventIds);
    query.setParameter("identityId", identityId);
    return query.getResultList();
  }

}
