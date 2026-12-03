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

  Scenario: SubmitPending_WorklogIsDeleted_PendingTimeRecreated
    Given it is 10:00 on 2026-12-01
    And I worked on "ABC-12" from 09:00 to 09:30
    And the pending time is submitted
    And the "ABC-12" worklog is deleted in Tempo
    And it is 10:30 on 2026-12-01
    And I worked on "ABC-12" from 09:30 to 10:20
    When the pending time is submitted
    Then the submission reports no failure
    And Tempo has these worklogs:
      | issue  | start | minutes |
      | ABC-12 | 09:30 | 50      |

  Scenario: SubmitPending_TempoReadIsForbidden_PermissionRequested
    Given it is 11:00 on 2026-12-01
    And Tempo does not accept the API token
    And I worked on "ABC-12" from 09:00 to 09:45
    When the pending time is submitted
    Then the submission reports "Allow this connection to read your Tempo worklogs"
    And 45 minutes of tracked time are still pending

  Scenario: SubmitPending_JiraTokenIsMissing_SetupRequested
    Given it is 11:00 on 2026-12-01
    And no Jira API token is set
    And I worked on "ABC-12" from 09:00 to 09:45
    When the pending time is submitted
    Then the submission reports "Set your Jira site URL, email and API token"
    And 45 minutes of tracked time are still pending
    And Tempo has these worklogs:
      | issue | start | minutes |

  Scenario: SubmitPending_IssueIsUnknown_OtherIssuesLogged
    Given it is 11:00 on 2026-12-01
    And I worked on "XYZ-9" from 09:00 to 09:30
    And I worked on "ABC-12" from 09:30 to 10:00
    When the pending time is submitted
    Then the submission reports "XYZ-9"
    And 30 minutes of tracked time are still pending
    And Tempo has these worklogs:
      | issue  | start | minutes |
      | ABC-12 | 09:30 | 30      |

  Scenario: SubmitPending_NoSlotFitsBeforeNow_TimeKeptQuietly
    Given it is 09:58 on 2026-12-01
    And Tempo already has "Night shift" at 00:00 for 570 minutes
    And I worked on "ABC-12" from 09:30 to 09:58
    When the pending time is submitted
    Then the submission reports no failure
    And 28 minutes of tracked time are still pending
    And Tempo has these worklogs:
      | issue | start | minutes |
      | -     | 00:00 | 570     |

  Scenario: SubmitPending_AnotherIssueIntervenes_StretchSplit
    Given it is 11:00 on 2026-12-01
    And the Jira issue "XYZ-9" is "Fix flaky build"
    And I worked on "ABC-12" from 09:00 to 09:30
    And I worked on "XYZ-9" from 09:30 to 10:00
    And I worked on "ABC-12" from 10:00 to 10:30
    When the pending time is submitted
    Then Tempo has these worklogs:
      | issue  | start | minutes |
      | ABC-12 | 09:00 | 30      |
      | XYZ-9  | 09:30 | 30      |
      | ABC-12 | 10:00 | 30      |

  Scenario: SubmitPending_BreakExceedsMergeGap_NewWorklogStarted
    Given it is 15:00 on 2026-12-01
    And pauses up to 30 minutes are merged
    And I worked on "ABC-12" from 09:00 to 10:00
    And I worked on "ABC-12" from 13:00 to 14:00
    When the pending time is submitted
    Then Tempo has these worklogs:
      | issue  | start | minutes |
      | ABC-12 | 09:00 | 60      |
      | ABC-12 | 13:00 | 60      |

  Scenario: SubmitPending_PauseWithinMergeGap_PauseLoggedInOneWorklog
    Given it is 15:00 on 2026-12-01
    And pauses up to 30 minutes are merged
    And I worked on "ABC-12" from 09:00 to 09:30
    And I worked on "ABC-12" from 09:50 to 10:30
    When the pending time is submitted
    Then Tempo has these worklogs:
      | issue  | start | minutes |
      | ABC-12 | 09:00 | 90      |

  Scenario: SubmitPending_TimeIsFromYesterday_TimeDiscarded
    Given it is 09:00 on 2026-12-01
    And I worked on "ABC-12" from 16:00 to 17:00 on 2026-11-30
    And I worked on "ABC-12" from 08:00 to 08:30
    When the pending time is submitted
    Then 0 minutes of tracked time are still pending
    And Tempo has these worklogs:
      | date       | issue  | start | minutes |
      | 2026-12-01 | ABC-12 | 08:00 | 30      |

  Scenario Outline: SubmitPending_RoundingIs<rounding>Minutes_WorklogAlignedToGrid
    Given it is 11:00 on 2026-12-01
    And worklogs are rounded to <rounding> minutes
    And I worked on "ABC-12" from 09:07 to 09:52
    When the pending time is submitted
    Then Tempo has these worklogs:
      | issue  | start   | minutes   |
      | ABC-12 | <start> | <minutes> |

    Examples:
      | rounding | start | minutes |
      | 5        | 09:05 | 45      |
      | 15       | 09:00 | 45      |
      | 30       | 09:00 | 60      |

  Scenario: SubmitPending_TemplateIsSet_DescriptionFilled
    Given it is 11:00 on 2026-12-01
    And the worklog description template is "{issue}: {summary}"
    And I worked on "ABC-12" from 09:00 to 09:30
    When the pending time is submitted
    Then Tempo has these worklogs:
      | issue  | start | minutes | description            |
      | ABC-12 | 09:00 | 30      | ABC-12: New login page |

  Scenario: SubmitPending_TempoRejectsWorklog_TimeKeptPending
    Given it is 11:00 on 2026-12-01
    And Tempo rejects new worklogs with "Issue ABC-12 is closed"
    And I worked on "ABC-12" from 09:00 to 09:45
    When the pending time is submitted
    Then the submission reports "Issue ABC-12 is closed"
    And 45 minutes of tracked time are still pending
    And Tempo has these worklogs:
      | issue | start | minutes |
