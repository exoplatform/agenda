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
   * The date of a series this result shows, with or without a row of its own,
   * null for a single event. The result's own id stays the series'.
   */
  private Event        shownDate;

  /**
   * Whether the reader sees the series itself as busy time only, when the
   * result shows one of its dates: {@link #isMasked()} is then the date's.
   */
  private boolean      seriesMasked;

}
