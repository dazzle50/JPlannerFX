# JPlannerFX

JPlannerFX is an open-source desktop project planner built with JavaFX and JTableFX. Edit tasks in a spreadsheet-style table, calculate dates from dependencies and working calendars, and review the plan in a linked Gantt chart.

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](https://www.gnu.org/licenses/gpl-3.0)
[![Release](https://img.shields.io/github/v/release/dazzle50/JPlannerFX)](https://github.com/dazzle50/JPlannerFX/releases)
[![Ask DeepWiki](https://img.shields.io/badge/Ask-DeepWiki-6E56CF)](https://deepwiki.com/dazzle50/JPlannerFX)

## Tasks and Gantt

![Website release plan showing scheduled dates, linked task bars, milestones and a deadline marker](images/tasks-and-gantt.png)

- Edit task durations, predecessors, deadlines and end rounding in the task table. Indent tasks into collapsible groups when organising a plan.
- Explore the Gantt chart with zoom, **Fit all**, configurable time axes and shading for non-working days. The right-click **Allocation height** option shows how resource use varies over time, with full height representing each task's peak allocation.
- Undo and redo ordinary plan edits. Save and reopen XML plans, including complete or partial schedules and their out-of-date status. For repaired or recovered XML, **File → Recovery Report…** explains what changed. Save the recovered plan as a separate copy.

## Working calendars

Define day types with one or more working periods and a weight in equivalent working days. Assign those day types to repeating calendar cycles and override individual dates for holidays or special shifts.

![Days tab showing closed, split, short and evening shifts with their working periods](images/working-days.png)

## Try scheduling

1. Start a new plan with **File → New**. In **Plan**, check the **Default start** and **Default calendar**.
2. In **Tasks & Gantt**, enter a task on row 1 called **Draft plan** with duration `4 H`. On row 2, enter **Review plan** with duration `2 H` and predecessor `1`. Keep both tasks at outline level zero, select **ASAP - duration**, and leave **Resources** blank.
3. Choose **Edit → Schedule** or press **F9**. The second task starts at or after the first task's scheduled finish. Right-click the Gantt chart and choose **Fit all** to see both tasks.
4. Check the main window title for schedule status. On the **Plan** tab, hover over **Schedule** for details of an incomplete run. With **Edit → Automatic Scheduling** off (the default), editing a duration leaves the previous dates visible and marks the schedule **Out of date** until you run F9 again.

The scheduler supports duration, fixed-work and **Fixed period** tasks with finish-to-start (FS), start-to-start (SS), finish-to-finish (FF) and start-to-finish (SF) dependencies. For example, predecessor `1FF` requires the task to finish at or after row 1 finishes. Summary rows can participate in dependencies and roll up dates and work from their children. Links accept signed offsets in working seconds/minutes/hours, project equivalent days and elapsed weeks/months/years. Some resource-dependent finish links have additional restrictions. An incomplete run can retain verified dates and allocations. See **Report → Schedule Exceptions** for details of incomplete or rejected runs.

In **Resources**, assign individual resources or use group tags. A bare tag `XX` requests up to one unit across the matches. Use `XX[1.25]` for a different cap, `XX[50%]` for a share of configured capacity or `XX[all]` for all remaining capacity. Overlapping tags share capacity without double-counting. Use **Report → Resource Task Allocations** to see where capacity was used and **Report → Resource Availability** to find spare working time.

For **Fixed period** tasks, enter Start and End and optionally assign resources. Scheduling measures work within the entered interval. End rounding can extend the Gantt bar and keep allocated capacity occupied after work stops.

Press **F9** to schedule the whole outline, including collapsed groups. Each summary uses its own finish rounding and deadline. Turn on **Edit → Automatic Scheduling** to recalculate after changes to scheduling inputs. Use **Edit → Clear Schedule** to discard calculated dates and allocations while keeping your task inputs.

For **ASAP - work** and **Start on - work**, enter a target in resource-seconds (`S`), resource-minutes (`M`), resource-hours (`H`), equivalent resource-days (`d`), or weeks (`w`), months (`m`) and years (`y`) based on the project calendar. Scheduling calculates dates from available resource capacity and shows Duration in project-calendar equivalent days. Saved plans retain the target, measured work and allocations.

## Getting started

### Run a packaged JAR

Use Java 25 with JavaFX 25. For a bundled JavaFX runtime, see [Azul Zulu JDK FX](https://www.azul.com/downloads/?package=jdk-fx).

The steps below use a packaged build. To try the current source, use the Eclipse setup. Packaged builds are listed under [GitHub Releases](https://github.com/dazzle50/JPlannerFX/releases). Replace `JPlannerFX.jar` with your downloaded filename.

```text
java -jar JPlannerFX.jar
```

For a separate JavaFX SDK, set `PATH_TO_FX` to its `lib` directory and supply the module path. See the [OpenJFX setup guide](https://openjfx.io/openjfx-docs/).

**PowerShell**

```powershell
java --module-path "$env:PATH_TO_FX" --add-modules javafx.controls -jar JPlannerFX.jar
```

**Linux/macOS**

```sh
java --module-path "$PATH_TO_FX" --add-modules javafx.controls -jar JPlannerFX.jar
```

### Run from source in Eclipse

1. Import the checkout using **File → Import → General → Existing Projects into Workspace**. Set the project's Java build path and compiler to JDK 25.
2. Add the JTableFX library to the classpath. The [Eclipse project configuration](.classpath) expects `lib/JTableFX 2026-11-12.jar`, which is a local dependency. Use the matching snapshot or build a compatible JAR from [JTableFX](https://github.com/dazzle50/JTableFX) and update the library entry.
3. If JavaFX is installed separately, add the JavaFX SDK libraries to the module path and configure the launch with `--module-path` and `--add-modules javafx.controls`.
4. Run `rjc.jplanner.Main` as a Java application.

## Licence

Source headers specify the GNU General Public License, version 3 or later. See [LICENSE](LICENSE).
