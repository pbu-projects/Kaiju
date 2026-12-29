## Overview

Closes #ISSUE_NUMBER. <!-- Replace ISSUE_NUMBER, use "Refs" for partial work, or delete this line if there is no issue. -->

Please provide a brief, plain-language description of the goal and practical value of this Pull Request.

<details>
<summary><h2>File-by-File Breakdown</h2></summary>

To ensure that all changes are deliberate and understood (especially when using AI assistants), please explain the changes made in each file or logical group of files.

* **`file_or_directory_name`**:
  * *Why did this change?* (e.g., "Updated to handle the new login cookie flags.")
  * *What changed?* (e.g., "Added a new config property and validation check.")
* **`another_file`**:
  * *Why did this change?*
  * *What changed?*

</details>

<details>
<summary><h2>Test Validation (Journeys & Personas)</h2></summary>

Group tests by each user journey from the linked GitHub issue (#ISSUE_NUMBER) in plain language. Link each checklist ID to its Spock test line using the commit SHA so links stay working after the branch is deleted:
`` [`J1-1`](https://github.com/pbu-projects/Kaiju/blob/<commit-sha>/src/test/groovy/lol/pbu/kaiju/<feature>/<SpecName>.groovy#L<line>) ``

If there is no linked issue checklist, list the personas and journeys tested in plain language.

* **Personas & Journeys Tested:**
  * Journey 1 (Plain-language user journey from the issue, e.g., Volunteer signing up for a shift): link `J1-1`, `J1-2`, ... to their Spock test lines
  * Journey 2 (Plain-language user journey from the issue, e.g., Charity admin managing group members): link `J2-1`, `J2-2`, ... to their Spock test lines
* **Portions of User Journeys Tested:** (e.g., All checklist tests `J1-1`-`J1-4` and `J2-1`-`J2-3` from the linked issue.)
* **Portions of User Journeys Left Untested:** (e.g., Live external proxy setup, email delivery saved for a later milestone, or browser-only behavior.)
* **Scenarios Covered:** (e.g., Full local `./gradlew test validateMarkdown` run passing across happy paths, permission denials, and edge cases.)

</details>

## Checklist

- [ ] I have personally reviewed all changes in this PR.
- [ ] I understand the code being submitted and can explain why it was written this way.
- [ ] If there is a linked issue checklist, each covered item is linked to its Spock test above and checked off on the issue.
- [ ] Tests have been run locally and all pass.
- [ ] Relevant documentation has been updated.
