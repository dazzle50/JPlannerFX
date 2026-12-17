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
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the        *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.plan.schedule;

import java.util.Objects;
import java.util.Set;

import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.TimeSpan.Unit;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.TaskCalculatedValues;
import rjc.jplanner.plan.tasks.TaskTiming;
import rjc.jplanner.plan.tasks.TaskType;
import rjc.jplanner.plan.tasks.TaskWarning;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/*********************** Staged dates, quantities and warnings for one task **********************/
/*************************************************************************************************/

public record TaskResult( TaskTiming timing, TaskCalculatedValues values, Set<TaskWarning> warnings )
{
  /***************************************** constructor *****************************************/
  public TaskResult
  {
    // retain immutable staged fields without applying them to the live plan
    Objects.requireNonNull( timing, "timing" );
    Objects.requireNonNull( values, "values" );
    warnings = Set.copyOf( warnings );
  }

  /************************************** validateIntrinsic **************************************/
  public void validateIntrinsic( int row )
  {
    // check consistency of the saved timing and duration regardless of the current inputs
    var start = timing.getStart();
    var finish = timing.getEnd();
    if ( timing.getRoundedEnd() != null && timing.getEndStatus() != null )
      throw invalid( row, "Rounded finish conflicts with end status" );

    // allow older project results to show a rounded end without a start
    if ( row != 0 && timing.getRoundedEnd() != null && ( start == null || timing.getStartStatus() != null ) )
      throw invalid( row, "Rounded finish requires a validated start" );

    // an entered date can still be shown alongside a conflict
    if ( start != null && finish != null && timing.getStartStatus() == null && timing.getEndStatus() == null
        && start.toSerialMilliseconds() > finish.toSerialMilliseconds() )
      throw invalid( row, "Finish precedes start" );

    if ( values.getDuration() != null )
      validateSpan( row );
  }

  /************************************ validateAgainstInputs ************************************/
  public void validateAgainstInputs( Task task, int row, boolean summary, boolean complete, boolean emptyProject )
  {
    // check a fresh result against the task role and scheduling inputs it describes
    TaskType type = task.getTaskType();
    if ( !summary )
    {
      task.validateScheduledTiming( timing );
      if ( type.hasFixedWork() )
      {
        var target = (TimeSpan) task.getValue( Task.FIELD.Work.ordinal() );
        if ( target == null )
          throw invalid( row, "Missing work target" );
        if ( !isWorkingUnit( target.getUnit() ) )
          throw invalid( row, "Invalid work target unit" );
      }
    }

    if ( complete )
    {
      if ( values.getWorkMillis() == null || values.getWorkDays() == null )
        throw invalid( row, "Missing calculated work" );
      if ( emptyProject )
      {
        if ( timing.getStart() != null || timing.getEnd() != null )
          throw new IllegalArgumentException( "Empty project cannot have scheduled dates" );
        if ( values.getDuration() != null )
          throw new IllegalArgumentException( "Empty project cannot have a calculated duration" );
        return;
      }
      validateSpan( row );
    }

    if ( complete || values.getDuration() != null )
    {
      // summaries, fixed periods and fixed work measure project-calendar equivalent days
      var target = (TimeSpan) task.getValue( Task.FIELD.Duration.ordinal() );
      Unit unit = summary || type == TaskType.FIXED_PERIOD || type.hasFixedWork() ? Unit.DAYS
          : target == null ? null : target.getUnit();
      // older schedule caches omit elapsed duration even when their dates are complete
      if ( unit == null || ( values.getDuration() == null ? isWorkingUnit( unit ) : values.getDurationUnit() != unit ) )
        throw invalid( row, "Invalid calculated duration" );
    }
  }

  /**************************************** validateSpan ******************************************/
  private void validateSpan( int row )
  {
    // a measured duration or complete task needs a validated start and rounded finish
    if ( timing.getStart() == null || timing.getRoundedEnd() == null || timing.getStartStatus() != null
        || timing.getEndStatus() != null )
      throw invalid( row, "Incomplete dates" );
  }

  /**************************************** isWorkingUnit *****************************************/
  private static boolean isWorkingUnit( Unit unit )
  {
    // distinguish working-time and equivalent-day units from elapsed calendar units
    return unit == Unit.SECONDS || unit == Unit.MINUTES || unit == Unit.HOURS || unit == Unit.DAYS;
  }

  /******************************************* invalid *******************************************/
  private static IllegalArgumentException invalid( int row, String reason )
  {
    // identify the result row for callers reporting a validation failure
    return new IllegalArgumentException( reason + " for scheduled task " + row );
  }

  /*************************************** calculateWarnings *************************************/
  static Set<TaskWarning> calculateWarnings( DateTime start, DateTime normalFinish, DateTime finish, DateTime deadline,
      Double workMillis )
  {
    // report zero work and missed deadlines for the known date bounds
    boolean zeroWork = workMillis != null && workMillis == 0.0 && start != null && normalFinish != null
        && normalFinish.toSerialMilliseconds() > start.toSerialMilliseconds();
    boolean deadlineExceeded = finish != null && deadline != null
        && finish.toSerialMilliseconds() > deadline.toSerialMilliseconds();
    if ( zeroWork )
      return deadlineExceeded ? Set.of( TaskWarning.ZERO_WORK, TaskWarning.DEADLINE_EXCEEDED )
          : Set.of( TaskWarning.ZERO_WORK );
    return deadlineExceeded ? Set.of( TaskWarning.DEADLINE_EXCEEDED ) : Set.of();
  }
}
