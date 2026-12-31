package org.exoplatform.agenda.rest.model;

import java.util.List;
import java.util.Map;

import org.exoplatform.agenda.constant.EventAvailability;
import org.exoplatform.agenda.constant.EventStatus;
import org.exoplatform.agenda.constant.EventVisibility;
import org.exoplatform.agenda.model.EventConference;
import org.exoplatform.agenda.model.EventPermission;
import org.exoplatform.social.rest.entity.IdentityEntity;

import lombok.*;

@Data
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class EventSearchResultEntity extends EventEntity {

  private static final long serialVersionUID = 5124367759439151153L;

  public EventSearchResultEntity(final long id,
                                 final EventEntity parent,
                                 final String remoteId,
                                 final long remoteProviderId,
                                 final String remoteProviderName,
                                 final CalendarEntity calendar,
                                 final IdentityEntity creator,
                                 final IdentityEntity modifier,
                                 final String created,
                                 final String updated,
                                 final String summary,
                                 final String description,
                                 final String location,
                                 final String color,
                                 final String timeZoneId,
                                 final String start,
                                 final String end,
                                 final boolean allDay,
                                 final EventAvailability availability,
                                 final EventVisibility visibility,
                                 final EventStatus status,
                                 final EventRecurrenceEntity recurrence,
                                 final EventOccurrenceEntity occurrence,
                                 final EventPermission acl,
                                 final List<EventAttendeeEntity> attendees,
                                 final List<EventConference> conferences,
                                 final List<EventReminderEntity> reminders,
                                 final boolean allowAttendeeToUpdate,
                                 final boolean allowAttendeeToInvite,
                                 final Map<String, String> parameters,
                                 final boolean sendInvitation,
                                 final Boolean open,
                                 List<String> excerpts) {
    super(id,
          parent,
          remoteId,
          remoteProviderId,
          remoteProviderName,
          calendar,
          creator,
          modifier,
          created,
          updated,
          summary,
          description,
          location,
          color,
          timeZoneId,
          start,
          end,
          allDay,
          availability,
          visibility,
          status,
          recurrence,
          occurrence,
          acl,
          null,
          attendees,
          conferences,
          reminders,
          allowAttendeeToUpdate,
          allowAttendeeToInvite,
          parameters,
          sendInvitation,
          false,
          open,
          // A search hit is built from the index, which carries no capacity:
          // null means "unknown", like open there
          null,
          0,
          0,
          null);
    this.excerpts = excerpts;
  }

  private List<String> excerpts;

  /**
   * The id of the date a series is shown at, which opens it with the id of the
   * series; null for a single event. The attendees and the answer, when asked
   * for, stay the series'.
   */
  private String       shownOccurrenceId;

}
