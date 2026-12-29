package org.exoplatform.agenda.model;

import java.util.List;

import lombok.*;

@Data
@AllArgsConstructor
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class EventSearchResult extends Event {

  private List<String> excerpts;

  private boolean      recurrent;

  /**
   * The date of a series whose start and end this result shows, null for a
   * single event, a series without any date or one whose dates read all have a
   * row of their own. The result's own id stays the series'.
   */
  private Event        shownDate;

}
