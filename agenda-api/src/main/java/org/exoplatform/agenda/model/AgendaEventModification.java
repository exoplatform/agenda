package org.exoplatform.agenda.model;

import java.time.ZonedDateTime;
import java.util.HashSet;
import java.util.Set;

import org.exoplatform.agenda.constant.AgendaEventModificationType;

import lombok.*;

@Data
@NoArgsConstructor
public class AgendaEventModification {

  private long                             eventId;

  private long                             calendarId;

  private long                             modifierId;

  private Set<AgendaEventModificationType> modificationTypes;

  /**
   * The start the event had before this change, when the change was compared
   * with the stored event; null otherwise. On a series split off another, the
   * start the split's first date had in the series it comes from, only when
   * the split changes the dates: null when it keeps them. Transient: this
   * object is also the web-socket message of the change, which needs no former
   * dates.
   */
  private transient ZonedDateTime          formerStart;

  /**
   * The end the event had before this change, when the change was compared
   * with the stored event; null otherwise. Transient, as the start.
   */
  private transient ZonedDateTime          formerEnd;

  /**
   * The identities of the attendees who had accepted the event before this
   * change, read before it was saved; null when the change did not read them.
   * A move of a confirmed or tentative event starts every answer over but the
   * modifier's, so a listener reading the answers afterwards no longer sees
   * who had accepted. Transient, as the former dates.
   */
  private transient Set<Long>              formerAcceptedIdentityIds;

  /**
   * The event as it was before it was deleted; null on any other change. Its
   * row is gone once the deletion is told, so a listener reads its title,
   * dates and recurrence here. Transient, as the former dates, and left out of
   * the text form: it holds the event's own text.
   */
  @ToString.Exclude
  private transient Event                  formerEvent;

  /**
   * The series that holds the dates from the split on, when this change is the
   * shortening of a series by a "this and upcoming" change; 0 on any other
   * change. Transient, as the former dates.
   */
  private transient long                   followingEventId;

  /**
   * The identities of the attendees this change took out of the event; for the
   * shortening of a series by a "this and upcoming" change, those its
   * continuation leaves out. Null or empty when it took nobody out. Transient,
   * as the former dates.
   */
  private transient Set<Long>              removedIdentityIds;

  /**
   * Whether this change ends the series sooner, so that its last dates are
   * gone: an end that moves with the series is no such change. Transient, as
   * the former dates.
   */
  private transient boolean                shortened;

  /**
   * Whether this change confirms again a cancelled event, such as a deletion of
   * one date undone. Transient, as the former dates.
   */
  private transient boolean                restored;

  /**
   * Builds a change of an event with what changed.
   *
   * @param eventId the event
   * @param calendarId its calendar
   * @param modifierId the identity of the user who changed it
   * @param modificationTypes what changed
   */
  public AgendaEventModification(long eventId,
                                 long calendarId,
                                 long modifierId,
                                 Set<AgendaEventModificationType> modificationTypes) {
    this(eventId, calendarId, modifierId);
    this.modificationTypes = modificationTypes;
  }

  public AgendaEventModification(long eventId, long calendarId, long modifierId) {
    this.eventId = eventId;
    this.calendarId = calendarId;
    this.modifierId = modifierId;
  }

  public void addModificationType(AgendaEventModificationType modificationType) {
    if (modificationTypes == null) {
      modificationTypes = new HashSet<>();
    }
    modificationTypes.add(modificationType);
  }

  public void removeModification(AgendaEventModificationType modificationType) {
    if (modificationTypes != null) {
      modificationTypes.remove(modificationType);
    }
  }

  public boolean hasModification(AgendaEventModificationType modificationType) {
    return modificationTypes != null && modificationTypes.contains(modificationType);
  }

  public boolean hasModifiedDate() {
    return modificationTypes != null && (modificationTypes.contains(AgendaEventModificationType.START_DATE_UPDATED)
        || modificationTypes.contains(AgendaEventModificationType.END_DATE_UPDATED));
  }

  public void addModificationTypes(Set<AgendaEventModificationType> eventModifications) {
    if (eventModifications != null && !eventModifications.isEmpty()) {
      modificationTypes.addAll(eventModifications);
    }
  }
}
