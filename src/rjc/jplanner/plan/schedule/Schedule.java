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

import java.util.Objects;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.PlanValidationFailure;
import rjc.table.Utils;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/******************** Entry points for preflight and bounded task-date staging *******************/
/*************************************************************************************************/

public final class Schedule
{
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
      var calculation = TaskDateCalculation.forPlan( plan, false );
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
    apply( plan, DateTime.MAX_VALUE, true );
  }

  /****************************************** schedule *******************************************/
  // synchronous applied attempt; callers must serialize model edits until publication completes.
  public static void schedule( Plan plan, DateTime limit )
  {
    // apply an attempt within the caller's inclusive horizon after workload admission
    apply( plan, limit, false );
  }

  /******************************************** apply ********************************************/
  private static void apply( Plan plan, DateTime limit, boolean countCalendarWork )
  {
    // admit the run, calculate new results and publish one coherent attempt
    Objects.requireNonNull( plan, "plan" );
    Utils.trace( "SCHEDULE begin", "limit=", limit );

    // record preflight rejection separately because the retained result still describes an earlier run
    TaskDateCalculation calculation;
    TaskDateCalculation.AdmittedCalculation<TaskResult> admission;
    try
    {
      calculation = TaskDateCalculation.forPlan( plan, countCalendarWork );
      admission = calculation.admitResultsWithProject( limit );
    }
    catch ( RuntimeException failure )
    {
      // show validation details and keep unexpected exception text in the log
      Utils.trace( "SCHEDULE could not start", failure );
      String reason = failure instanceof PlanValidationFailure ? failure.getMessage() : null;
      plan.setSchedulePreflightFailure( reason == null || reason.isBlank() ? "An unexpected error occurred." : reason );
      throw failure;
    }

    try
    {
      plan.resetCalculatedResults();
      var staged = calculation.stagePlanResults( admission );

      // report a plan-wide stop ahead of local failures, which remain visible on the affected tasks
      String reason = calculation.getCalculationLimitReason();
      if ( reason == null && staged.firstFailure() != null )
        reason = staged.firstFailure().getMessage();

      plan.publishSchedule( staged.results(), staged.allocations(), true,
          reason == null ? ScheduleOutcome.COMPLETE : ScheduleOutcome.PARTIAL, reason, false );
      Utils.trace( "SCHEDULE applied", "tasks=", staged.results().size(), plan.getScheduleOutcome(), reason );
    }
    catch ( RuntimeException failure )
    {
      abort( plan, failure );
      throw failure;
    }
  }

  /******************************************** abort ********************************************/
  private static void abort( Plan plan, RuntimeException failure )
  {
    // clear results left by an unexpected failure and record whether cleanup succeeded
    Utils.trace( "SCHEDULE stopped unexpectedly", failure );
    String reason = "Scheduling stopped unexpectedly. Results were cleared.";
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
      plan.clearAllocationResults();
      Utils.trace( "SCHEDULE could not clear results", cleanup );
      reason = "Scheduling stopped unexpectedly. Remaining results may be wrong.";
    }
    plan.setScheduleOutcome( ScheduleOutcome.PARTIAL, reason );
    if ( cleanupFailed )
      plan.markScheduleOutOfDate();
  }

}
