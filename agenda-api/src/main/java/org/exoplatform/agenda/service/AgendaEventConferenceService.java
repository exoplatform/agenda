package org.exoplatform.agenda.service;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.exoplatform.agenda.constant.AgendaEventModificationType;
import org.exoplatform.agenda.model.Event;
import org.exoplatform.agenda.model.EventConference;

public interface AgendaEventConferenceService {

  /**
   * Return the list of conferences of an event
   * 
   * @param eventId agenda {@link Event} identifier
   * @return {@link List} of {@link EventConference}, without a link that runs a
   *         script, which stays stored
   */
  public List<EventConference> getEventConferences(long eventId);

  /**
   * Save conferences for an {@link Event}
   * 
   * @param eventId Technical identifier of {@link Event}
   * @param conferences {@link List} of {@link EventConference}
   * @return {@link Set} of {@link AgendaEventModificationType} containing
   *         modifications made on event conferences
   */
  Set<AgendaEventModificationType> saveEventConferences(long eventId, List<EventConference> conferences);

  /**
   * Retrieves the conferences of several events at once. No access is checked:
   * the caller has decided which events its user may read.
   *
   * @param eventIds event identifiers
   * @return one entry per requested event, as
   *         {@link #getEventConferences(long)} returns it
   */
  public Map<Long, List<EventConference>> getEventConferencesByEventIds(Collection<Long> eventIds);

}
