# Changelog
All notable changes to this project will be documented in this file.

## Unreleased
- Pauses on the same issue up to *Merge pauses up to* (default 30 minutes) are logged as part of
  the worklog instead of leaving gaps in Tempo. Finished stretches that round to zero are rounded
  up to one increment instead of being discarded, unless under a minute was tracked.
- Initial version: tracks active time per project and logs it to Tempo Cloud as one worklog per
  Jira issue and day. The issue comes from the branch name, a manual choice, or a project default.
  Worklogs are sent automatically at an interval or on demand. Works in every JetBrains IDE.
