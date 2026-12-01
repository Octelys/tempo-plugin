Feature: Submitting tracked time to Tempo
  Tracked time reaches Tempo as one worklog per stretch of work, on the rounding grid,
  never over another worklog and never ending in the future.

  Background:
    Given worklogs are rounded to 5 minutes
    And the Jira issue "ABC-12" is "New login page"

  Scenario: SubmitPending_StartIsOffGrid_StartRoundedDown
    Given it is 11:00 on 2026-12-01
    And I worked on "ABC-12" from 09:02 to 09:49
    When the pending time is submitted
    Then Tempo has these worklogs:
      | issue  | start | minutes | description    |
      | ABC-12 | 09:00 | 45      | New login page |

  Scenario: SubmitPending_SlotIsLogged_WorklogPlacedAfter
    Given it is 11:00 on 2026-12-01
    And Tempo already has "Stand-up" at 09:00 for 30 minutes
    And I worked on "ABC-12" from 09:00 to 10:00
    When the pending time is submitted
    Then Tempo has these worklogs:
      | issue  | start | minutes | description    |
      | -      | 09:00 | 30      | Stand-up       |
      | ABC-12 | 09:30 | 30      | New login page |

  Scenario: SubmitPending_StretchContinues_WorklogUpdated
    Given it is 10:00 on 2026-12-01
    And I worked on "ABC-12" from 09:00 to 09:30
    And the pending time is submitted
    And it is 10:30 on 2026-12-01
    And I worked on "ABC-12" from 09:30 to 10:20
    When the pending time is submitted
    Then Tempo has these worklogs:
      | issue  | start | minutes |
      | ABC-12 | 09:00 | 80      |

  Scenario: SubmitPending_EndsInFuture_WorklogMovedEarlier
    Given it is 09:38 on 2026-12-01
    And I worked on "ABC-12" from 09:00 to 09:38
    When the pending time is submitted
    Then Tempo has these worklogs:
      | issue  | start | minutes |
      | ABC-12 | 08:55 | 40      |

  Scenario: SubmitPending_TempoRejectsWorklog_TimeKeptPending
    Given it is 11:00 on 2026-12-01
    And Tempo rejects new worklogs with "Issue ABC-12 is closed"
    And I worked on "ABC-12" from 09:00 to 09:45
    When the pending time is submitted
    Then the submission reports "Issue ABC-12 is closed"
    And 45 minutes of tracked time are still pending
    And Tempo has these worklogs:
      | issue | start | minutes |
