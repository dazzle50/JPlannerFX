/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.plan.schedule;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.TaskCalculatedValues;
import rjc.jplanner.plan.tasks.TaskTiming;
import rjc.jplanner.plan.tasks.TaskWarning;
import rjc.table.Utils;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/******************** Entry points for preflight and bounded task-date staging *******************/
/*************************************************************************************************/

public final class Schedule
{
  // validated staged fields for one task; none are applied to the live plan.
  static record TaskResult( TaskTiming timing, TaskCalculatedValues values, Set<TaskWarning> warnings )
  {
    /*************************************** constructor *****************************************/
    TaskResult
    {
      Objects.requireNonNull( timing, "timing" );
      Objects.requireNonNull( values, "values" );
      warnings = Set.copyOf( warnings );
    }
  }

  /***************************************** constructor *****************************************/
  private Schedule()
  {
    // use static entry points without retaining calculation state
  }

  /****************************************** schedule *******************************************/
  // synchronous preflight only; callers must serialize model edits throughout preparation.
  public static void schedule( Plan plan )
  {
    // validate supported inputs without resetting retained results
    Utils.trace( "SCHEDULE PREFLIGHT begin" );
    try
    {
      var calculation = new TaskDateCalculation( plan );
      Utils.trace( "SCHEDULE PREFLIGHT complete", "tasks=", calculation.getTaskCount(), "applied=false",
          "calculation=not implemented" );
    }
    catch ( RuntimeException failure )
    {
      Utils.trace( "SCHEDULE PREFLIGHT failed", failure.getClass().getSimpleName(), failure.getMessage() );
      throw failure;
    }
  }

  /**************************************** stageTaskDates ***************************************/
  // internal date staging only; callers must serialize model edits throughout this calculation.
  static Map<Task, TaskTiming> stageTaskDates( Plan plan, DateTime limit )
  {
    // stage bounded task timing without changing live dates, statuses or allocations
    Utils.trace( "SCHEDULE DATES begin", "limit=", limit );
    try
    {
      Objects.requireNonNull( plan, "plan" );
      Objects.requireNonNull( limit, "limit" );
      var staged = new TaskDateCalculation( plan ).admitDates( limit ).calculate();
      // retain the strict contract after considering independent work
      if ( staged.firstFailure() != null )
        throw staged.firstFailure();

      Map<Task, TaskTiming> timing = staged.results();
      Utils.trace( "SCHEDULE DATES complete", "tasks=", timing.size(), "limit=", limit, "applied=false" );
      return timing;
    }
    catch ( RuntimeException failure )
    {
      Utils.trace( "SCHEDULE DATES failed", failure.getClass().getSimpleName(), failure.getMessage() );
      throw failure;
    }
  }

  /************************************ stagePartialTaskDates ************************************/
  // internal date staging only; callers must serialize model edits throughout this calculation.
  static Map<Task, TaskTiming> stagePartialTaskDates( Plan plan, DateTime limit )
  {
    // return reliable available dates and explanations without changing live results
    Utils.trace( "SCHEDULE PARTIAL DATES begin", "limit=", limit );
    try
    {
      Objects.requireNonNull( plan, "plan" );
      Objects.requireNonNull( limit, "limit" );
      var staged = new TaskDateCalculation( plan ).admitDates( limit ).calculate();
      Map<Task, TaskTiming> timing = staged.results();
      Utils.trace( staged.firstFailure() == null ? "SCHEDULE PARTIAL DATES complete" : "SCHEDULE PARTIAL DATES partial",
          "tasks=", timing.size(), "limit=", limit, "applied=false" );
      return timing;
    }
    catch ( RuntimeException failure )
    {
      Utils.trace( "SCHEDULE PARTIAL DATES failed", failure.getClass().getSimpleName(), failure.getMessage() );
      throw failure;
    }
  }

  /************************************** stageTaskResults ***************************************/
  // strict internal staging; callers must serialize model edits throughout this calculation.
  static Map<Task, TaskResult> stageTaskResults( Plan plan, DateTime limit )
  {
    return stageTaskResults( plan, limit, false );
  }

  /*********************************** stagePartialTaskResults ***********************************/
  // retain validated partial fields and continue independent tasks without applying results.
  static Map<Task, TaskResult> stagePartialTaskResults( Plan plan, DateTime limit )
  {
    return stageTaskResults( plan, limit, true );
  }

  /************************************** stageTaskResults ***************************************/
  private static Map<Task, TaskResult> stageTaskResults( Plan plan, DateTime limit, boolean partial )
  {
    Utils.trace( "SCHEDULE RESULTS begin", "limit=", limit, "partial=", partial );
    try
    {
      Objects.requireNonNull( plan, "plan" );
      Objects.requireNonNull( limit, "limit" );
      var staged = new TaskDateCalculation( plan ).admitResults( limit ).calculate();
      IllegalArgumentException failure = staged.firstFailure();
      if ( failure != null && !partial )
        throw failure;
      Map<Task, TaskResult> results = staged.results();
      Utils.trace( failure == null ? "SCHEDULE RESULTS complete" : "SCHEDULE RESULTS partial", "tasks=", results.size(),
          "limit=", limit, "applied=false" );
      return results;
    }
    catch ( RuntimeException failure )
    {
      Utils.trace( "SCHEDULE RESULTS failed", failure.getClass().getSimpleName(), failure.getMessage() );
      throw failure;
    }
  }

}
