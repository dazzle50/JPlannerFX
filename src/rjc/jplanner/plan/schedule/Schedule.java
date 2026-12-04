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
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.TimeSpan;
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
      var calculation = new TaskDateCalculation( plan, false, true );
      validateProject( plan.getTask( 0 ) );
      Utils.trace( "SCHEDULE PREFLIGHT complete", "tasks=", calculation.getTaskCount(), "applied=false" );
    }
    catch ( RuntimeException failure )
    {
      Utils.trace( "SCHEDULE PREFLIGHT failed", failure.getClass().getSimpleName(), failure.getMessage() );
      throw failure;
    }
  }

  /******************************************** apply ********************************************/
  public static void apply( Plan plan )
  {
    // apply the automatic run with bounded calendar and allocation work across the stored date range
    apply( plan, DateTime.MAX_VALUE, new TaskDateCalculation( plan, true, true ) );
  }

  /****************************************** schedule *******************************************/
  // synchronous applied attempt; callers must serialize model edits until publication completes.
  public static void schedule( Plan plan, DateTime limit )
  {
    // apply an attempt within the caller's inclusive horizon after workload admission
    apply( plan, limit, new TaskDateCalculation( plan, false, true ) );
  }

  /******************************************** apply ********************************************/
  private static void apply( Plan plan, DateTime limit, TaskDateCalculation calculation )
  {
    // admit the run, calculate new results and publish one coherent attempt
    Utils.trace( "SCHEDULE begin", "limit=", limit );

    // reject unsupported inputs or workload before discarding the previous result
    Task project = plan.getTask( 0 );
    TimeSpan rounding = validateProject( project );
    var deadline = (DateTime) project.getValue( Task.FIELD.Deadline.ordinal() );
    var admission = calculation.admitResultsWithProject( limit );

    try
    {
      plan.resetCalculatedResults();
      var staged = admission.calculate();
      TaskResult projectResult = calculation.calculateProjectResult( limit, rounding, deadline );

      // report a plan-wide stop ahead of local failures, which remain visible on the affected tasks
      String reason = calculation.getCalculationLimitReason();
      if ( reason == null && staged.firstFailure() != null )
        reason = staged.firstFailure().getMessage();
      if ( reason == null && calculation.getTaskCount() > 0 && projectResult.timing().getRoundedEnd() == null )
        reason = projectResult.timing().getEndStatus();

      // staged ordinary results are bound to the task identities captured during preflight
      for ( var entry : staged.results().entrySet() )
      {
        Task task = entry.getKey();
        TaskResult result = entry.getValue();
        task.setTiming( result.timing() );
        task.setCalculatedValues( result.values() );
        task.setWarnings( result.warnings() );
      }
      plan.getTasks().setProjectTiming( projectResult.timing() );
      project.setCalculatedValues( projectResult.values() );
      project.setWarnings( projectResult.warnings() );

      // advertise the result only after all calculated fields and measured allocations are in place
      plan.setAllocations( staged.allocations() );
      plan.setScheduleOutcome( reason == null ? ScheduleOutcome.COMPLETE : ScheduleOutcome.PARTIAL, reason );
      Utils.trace( "SCHEDULE applied", "tasks=", staged.results().size(), plan.getScheduleOutcome(), reason );
    }
    catch ( RuntimeException failure )
    {
      abort( plan, failure );
      throw failure;
    }
  }

  /**************************************** validateProject ***************************************/
  private static TimeSpan validateProject( Task project )
  {
    // apply the same project-row restrictions in preflight and before starting a run
    if ( project.getValue( Task.FIELD.Resources.ordinal() ) != null )
      throw new IllegalArgumentException( "Project resource assignments are not supported in scheduling" );
    var predecessors = project.getPredecessors();
    if ( predecessors != null && predecessors.size() > 0 )
      throw new IllegalArgumentException( "Project predecessors are not supported in scheduling" );
    TimeSpan rounding = TimeSpan.parse( project.getValue( Task.FIELD.Rounding.ordinal() ) );
    if ( rounding != null && rounding.getQuantity() == 0 )
      throw new IllegalArgumentException( "Project end rounding must be positive or absent" );
    return rounding;
  }

  /******************************************** abort ********************************************/
  private static void abort( Plan plan, RuntimeException failure )
  {
    // clear results left by an unexpected failure and record whether cleanup succeeded
    String reason = "Scheduling aborted: " + failure;
    boolean cleanupFailed = false;
    try
    {
      plan.resetCalculatedResults();
    }
    catch ( RuntimeException cleanup )
    {
      if ( cleanup != failure )
        failure.addSuppressed( cleanup );
      cleanupFailed = true;
      plan.setAllocations( AllocationStore.empty() );
      reason += "; cleanup failed and remaining results are untrusted";
    }
    plan.setScheduleOutcome( ScheduleOutcome.PARTIAL, reason );
    if ( cleanupFailed )
      plan.markScheduleOutOfDate();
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
    // return the task fields from a complete staged result
    return stageMeasuredTaskResults( plan, limit, false ).results();
  }

  /*********************************** stagePartialTaskResults ***********************************/
  // retain validated partial fields and continue independent tasks without applying results.
  static Map<Task, TaskResult> stagePartialTaskResults( Plan plan, DateTime limit )
  {
    // return the task fields from any validated staged result
    return stageMeasuredTaskResults( plan, limit, true ).results();
  }

  /********************************** stageMeasuredTaskResults ***********************************/
  static TaskDateCalculation.StagedResults<TaskResult> stageMeasuredTaskResults( Plan plan, DateTime limit,
      boolean partial )
  {
    // stage task fields and their measured intervals together without applying them to the plan
    Utils.trace( "SCHEDULE RESULTS begin", "limit=", limit, "partial=", partial );
    try
    {
      Objects.requireNonNull( plan, "plan" );
      Objects.requireNonNull( limit, "limit" );
      var staged = new TaskDateCalculation( plan, false, true ).admitResults( limit ).calculate();
      IllegalArgumentException failure = staged.firstFailure();
      if ( failure != null && !partial )
        throw failure;
      Map<Task, TaskResult> results = staged.results();
      Utils.trace( failure == null ? "SCHEDULE RESULTS complete" : "SCHEDULE RESULTS partial", "tasks=", results.size(),
          "limit=", limit, "applied=false" );
      return staged;
    }
    catch ( RuntimeException failure )
    {
      Utils.trace( "SCHEDULE RESULTS failed", failure.getClass().getSimpleName(), failure.getMessage() );
      throw failure;
    }
  }

}
