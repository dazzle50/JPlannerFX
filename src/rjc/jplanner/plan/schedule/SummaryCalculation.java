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

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import rjc.jplanner.plan.PlanValidationFailure.InvalidInput;
import rjc.jplanner.plan.PlanValidationFailure.InvalidStructure;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.TimeSpan.Unit;
import rjc.jplanner.plan.calendars.WorkingCalendar;
import rjc.jplanner.plan.schedule.TaskDateCalculation.TaskFailure;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.TaskCalculatedValues;
import rjc.jplanner.plan.tasks.TaskHierarchy;
import rjc.jplanner.plan.tasks.TaskTiming;
import rjc.jplanner.plan.tasks.Tasks;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/*************************** Staged results for the project and summaries ************************/
/*************************************************************************************************/

final class SummaryCalculation
{
  private final TaskHierarchy                       m_hierarchy;                         // parent rows captured for this run
  private final Map<Task, Integer>                  m_summaryRows;                       // summary row by original task identity
  private final LinkedHashMap<Integer, SummaryTask> m_summaries = new LinkedHashMap<>(); // summary settings and results in model order

  /***************************************** constructor *****************************************/
  SummaryCalculation( Tasks tasks, TaskHierarchy hierarchy, boolean includeSummaries )
  {
    // capture summary inputs and identities before leaf scheduling starts
    m_hierarchy = hierarchy;
    var summaryRows = new IdentityHashMap<Task, Integer>();
    if ( includeSummaries )
      for ( int row = 0; row < tasks.size(); row++ )
        if ( row == 0 || hierarchy.hasChildren( row ) )
        {
          Task task = tasks.get( row );
          if ( summaryRows.putIfAbsent( task, row ) != null )
            throw new InvalidStructure( "Task " + row + " is repeated. Remove the duplicate row." );
          String label = row == 0 ? "Project" : "Summary task " + row;
          TimeSpan rounding = validateSummary( task, label );
          var deadline = (DateTime) task.getValue( Task.FIELD.Deadline.ordinal() );
          m_summaries.put( row, new SummaryTask( task, label, rounding, deadline, new SummaryRollup() ) );
        }

    m_summaryRows = Collections.unmodifiableMap( summaryRows );
  }

  /***************************************** constructor *****************************************/
  SummaryCalculation( SummaryCalculation source )
  {
    // reuse the captured outline and settings with empty accumulators for this replay
    m_hierarchy = source.m_hierarchy;
    m_summaryRows = source.m_summaryRows;
    source.m_summaries.forEach( ( row, summary ) -> m_summaries.put( row, new SummaryTask( summary.task(),
        summary.label(), summary.rounding(), summary.deadline(), new SummaryRollup() ) ) );
  }

  /**************************************** getSummaryRows ***************************************/
  Map<Task, Integer> getSummaryRows()
  {
    // provide the identity-based lookup used to distinguish summaries from schedulable leaves
    return m_summaryRows;
  }

  /******************************************** size *********************************************/
  int size()
  {
    // count summaries whose durations can consume admitted calendar work
    return m_summaries.size();
  }

  /****************************************** rounding *******************************************/
  TimeSpan rounding( int row )
  {
    // use the same captured rounding to derive and constrain the summary finish
    return m_summaries.get( row ).rounding();
  }

  /******************************************* addLeaf *******************************************/
  void addLeaf( int row, TaskResult result, boolean workComplete, boolean hasAllocationRows )
  {
    // accumulate a staged leaf in its immediate parent
    m_summaries.get( m_hierarchy.getParentIndex( row ) ).rollup().addChild( row, result, workComplete,
        hasAllocationRows );
  }

  /**************************************** appendResults ****************************************/
  IllegalArgumentException appendResults( Map<Task, TaskResult> results, IllegalArgumentException firstFailure,
      boolean noLeaves, DateTime limit, WorkingCalendar calendar, SummaryProfile profile )
  {
    // finish the deepest summaries before including them in the parent and project results
    for ( var entry : m_summaries.reversed().entrySet() )
    {
      int row = entry.getKey();
      SummaryTask summary = entry.getValue();
      SummaryRollup rollup = summary.rollup();
      boolean emptyProject = row == 0 && noLeaves;
      String startIssue = profile == null ? null : profile.m_startIssues.get( summary.task() );
      String finishIssue = profile == null ? null : profile.m_finishIssues.get( summary.task() );
      var result = calculateSummaryResult( rollup, summary.label(), limit, summary.rounding(), summary.deadline(),
          emptyProject, calendar, startIssue, finishIssue );
      results.put( summary.task(), result );
      if ( profile != null && rollup.m_horizonFailure )
        profile.m_horizonFailures.add( summary.task() );
      if ( firstFailure == null && !emptyProject && result.timing().getRoundedEnd() == null )
        firstFailure = new TaskFailure( result.timing().getEndStatus() );

      if ( row != 0 )
      {
        var parent = m_summaries.get( m_hierarchy.getParentIndex( row ) );
        parent.rollup().addChild( row, result, !rollup.m_missingWork, rollup.m_hasAllocationRows );
      }
    }
    return firstFailure;
  }

  /**************************************** validateSummary **************************************/
  private static TimeSpan validateSummary( Task task, String label )
  {
    // validate the inputs shared by the project row and outline summaries
    if ( task.getValue( Task.FIELD.Resources.ordinal() ) != null )
      throw new InvalidInput( label + " has a resource assignment. Move it to an individual task or remove it." );
    var predecessors = task.getPredecessors();
    if ( label.equals( "Project" ) && predecessors != null && predecessors.size() > 0 )
      throw new InvalidInput( "The project row can't be used in a dependency." );
    TimeSpan rounding = TimeSpan.parse( task.getValue( Task.FIELD.Rounding.ordinal() ) );
    if ( rounding != null && rounding.getQuantity() == 0 )
      throw new InvalidInput( label + ": End rounding must be positive or blank." );
    return rounding;
  }

  /************************************* calculateSummaryResult **********************************/
  private static TaskResult calculateSummaryResult( SummaryRollup rollup, String label, DateTime limit,
      TimeSpan rounding, DateTime deadline, boolean emptyProject, WorkingCalendar calendar, String startIssue,
      String finishIssue )
  {
    // derive the summary dates, calculated quantities and warnings from its validated child results
    DateTime start = rollup.m_missingStartRow != 0 ? null : rollup.m_start;
    DateTime normalFinish = rollup.m_missingFinishRow != 0 ? null : rollup.m_normalFinish;
    String startStatus = rollup.m_missingStartRow == 0 ? null
        : "Waiting for task " + rollup.m_missingStartRow + " to start.";
    String endStatus = rollup.m_missingFinishRow == 0 ? null
        : "Waiting for task " + rollup.m_missingFinishRow + " to finish.";
    if ( emptyProject )
    {
      startStatus = "Project has no scheduled tasks";
      endStatus = startStatus;
    }

    DateTime finish = null;
    if ( normalFinish != null )
    {
      try
      {
        DateTime rounded = EndRounding.roundUp( normalFinish, rounding );
        if ( rounded.toSerialMilliseconds() <= limit.toSerialMilliseconds() )
          finish = rounded;
        else
        {
          rollup.m_horizonFailure = finishIssue == null;
          endStatus = label + ": End rounding pushes the finish past " + TaskDateCalculation.warningDate( limit )
              + ". Use finer rounding or clear it.\nRounded finish: " + TaskDateCalculation.warningDate( rounded )
              + ".";
        }
      }
      catch ( ArithmeticException failure )
      {
        endStatus = TaskDateCalculation.roundingRangeReason( label, normalFinish );
      }
    }

    // an unverified constraint withholds its boundary before the result reaches its parent
    if ( !emptyProject && ( startIssue != null || start == null ) )
    {
      start = null;
      finish = null;
      if ( startIssue != null )
        startStatus = startIssue;
      if ( endStatus == null )
        endStatus = startStatus;
    }
    if ( finishIssue != null )
    {
      finish = null;
      endStatus = finishIssue;
    }

    // measure the summary span in project-calendar equivalent days
    Double duration = null;
    if ( start != null && finish != null )
      try
      {
        duration = calendar.equivalentDaysBetween( start, finish );
      }
      catch ( TaskFailure failure )
      {
        // the visit limit has recorded the partial reason; keep both validated dates
      }
    // keep measured credits even when some child work is unavailable
    boolean workAvailable = !rollup.m_missingWork || rollup.m_hasAllocationRows;
    var values = new TaskCalculatedValues( duration, duration == null ? null : Unit.DAYS,
        workAvailable ? rollup.m_work.getMillis() : null, workAvailable ? rollup.m_work.getDays() : null );
    var timing = new TaskTiming( start, normalFinish, startStatus, endStatus, finish );
    // summary work is derived from children, which carry any zero-work warnings
    return new TaskResult( timing, values,
        TaskResult.calculateWarnings( start, normalFinish, finish, deadline, null ) );
  }

  // accumulated child results for one summary
  private static final class SummaryRollup
  {
    private DateTime        m_start;                  // earliest validated child start
    private DateTime        m_normalFinish;           // latest rounded child finish
    private int             m_missingStartRow;        // first child with an unavailable start, or zero
    private int             m_missingFinishRow;       // first child with an unavailable finish, or zero
    private boolean         m_missingWork;            // a child's work has not been fully measured
    private boolean         m_hasAllocationRows;      // at least one child contributed allocation rows
    private boolean         m_horizonFailure;         // the summary's own rounded finish exceeds the horizon
    private final WorkTotal m_work = new WorkTotal(); // sum of the available child work credits

    /****************************************** addChild *******************************************/
    private void addChild( int row, TaskResult child, boolean workComplete, boolean hasAllocationRows )
    {
      // combine the child's validated boundaries and available work credits
      TaskTiming timing = child.timing();
      DateTime start = timing.getStart();
      if ( start == null || timing.getStartStatus() != null )
      {
        if ( m_missingStartRow == 0 )
          m_missingStartRow = row;
      }
      else if ( m_start == null || start.toSerialMilliseconds() < m_start.toSerialMilliseconds() )
        m_start = start;

      // parent rounding starts at the latest scheduled child finish
      DateTime finish = timing.getRoundedEnd();
      if ( finish == null )
      {
        if ( m_missingFinishRow == 0 )
          m_missingFinishRow = row;
      }
      else if ( m_normalFinish == null || finish.toSerialMilliseconds() > m_normalFinish.toSerialMilliseconds() )
        m_normalFinish = finish;

      // a zero-credit hold still counts as a measured row in a partial result
      m_missingWork |= !workComplete;
      m_hasAllocationRows |= hasAllocationRows;
      TaskCalculatedValues values = child.values();
      if ( values.getWorkMillis() != null )
        m_work.add( values.getWorkMillis(), values.getWorkDays() );
    }
  }

  // captured summary settings and the accumulator for its immediate children
  private record SummaryTask( Task task, String label, TimeSpan rounding, DateTime deadline, SummaryRollup rollup )
  {
  }
}
