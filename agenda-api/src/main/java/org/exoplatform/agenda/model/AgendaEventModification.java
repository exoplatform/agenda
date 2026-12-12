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
   * with the stored event; null otherwise. Transient: this object is also the
   * web-socket message of the change, which needs no former dates.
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
