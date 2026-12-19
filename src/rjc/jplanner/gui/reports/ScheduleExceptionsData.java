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

package rjc.jplanner.gui.reports;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.TaskTiming;
import rjc.jplanner.plan.tasks.TaskWarning;
import rjc.table.data.TableData;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/********************* Read-only table data for retained schedule exceptions *********************/
/*************************************************************************************************/

final class ScheduleExceptionsData extends TableData
{
  // exception categories available in the filter picker
  enum Filter
  {
    ALL( "All exceptions" ), DATES( "Date failures" ), DEADLINE( "Missed deadlines" ), ZERO_WORK( "No work scheduled" );

    private final String m_label; // text displayed in the filter picker

    /**************************************** constructor ****************************************/
    Filter( String label )
    {
      // store the display label for the filter
      m_label = label;
    }

    /****************************************** toString *****************************************/
    @Override
    public String toString()
    {
      // show the display label in the picker
      return m_label;
    }
  }

  // common task details shared by the task's exceptions
  private record TaskDetails( String label, boolean summary, DateTime start, DateTime finish, DateTime deadline )
  {
  }

  // one published warning or task timing diagnostic
  private record ExceptionRow( TaskDetails task, Filter category, String type, String reason )
  {
  }

  private static final String[]    HEADINGS     = { "Task", "Exception", "Reason", "Scheduled start",
      "Scheduled finish", "Current deadline" };                                                      // report column titles

  private final Plan               m_plan;                                                           // plan whose retained results are displayed
  private final List<ExceptionRow> m_exceptions = new ArrayList<>();                                 // all retained exceptions in display order
  private final List<ExceptionRow> m_visible    = new ArrayList<>();                                 // exceptions matching the active filters

  /***************************************** constructor *****************************************/
  ScheduleExceptionsData( Plan plan )
  {
    // configure the columns for retained task diagnostics
    m_plan = plan;
    setColumnCount( HEADINGS.length );
  }

  /******************************************** refresh ******************************************/
  void refresh()
  {
    // collect published date reasons ahead of warnings, both in task order
    m_exceptions.clear();
    if ( m_plan.getScheduleOutcome() == ScheduleOutcome.NONE )
      return;

    var tasks = m_plan.getTasks();
    var hierarchy = tasks.buildHierarchy();
    var warnings = new ArrayList<ExceptionRow>();
    boolean outOfDate = m_plan.isScheduleOutOfDate();
    String format = m_plan.getDateTimeFormat();
    for ( int number = 0; number < tasks.size(); number++ )
    {
      var task = tasks.get( number );
      if ( number == 0 ? !hierarchy.hasChildren( 0 ) : task.isBlank() )
        continue;

      var timing = task.getRetainedTiming();
      String startReason = diagnostic( timing.getStartStatus() );
      String finishReason = diagnostic( timing.getEndStatus() );
      var taskWarnings = task.getWarnings();
      if ( startReason == null && finishReason == null && taskWarnings.isEmpty() )
        continue;

      var details = new TaskDetails(
          number + " – " + ( number == 0 ? "Project" : task.getValue( Task.FIELD.Title.ordinal() ) ),
          number == 0 || hierarchy.hasChildren( number ), task.getDisplayStart(), task.getDisplayEnd(),
          (DateTime) task.getValue( Task.FIELD.Deadline.ordinal() ) );

      if ( startReason != null && startReason.equals( finishReason ) )
        m_exceptions.add( new ExceptionRow( details, Filter.DATES, "Start and finish unavailable", startReason ) );
      else
      {
        if ( startReason != null )
          m_exceptions.add( new ExceptionRow( details, Filter.DATES, "Start unavailable", startReason ) );
        if ( finishReason != null )
          m_exceptions.add( new ExceptionRow( details, Filter.DATES, "Finish unavailable", finishReason ) );
      }

      if ( taskWarnings.contains( TaskWarning.DEADLINE_EXCEEDED ) )
      {
        String reason = TaskWarning.DEADLINE_EXCEEDED.describe( task, outOfDate, format, false );
        if ( outOfDate )
          reason += "\nRun Schedule (F9) to check the current deadline.";
        warnings.add( new ExceptionRow( details, Filter.DEADLINE, "Deadline missed", reason ) );
      }
      if ( taskWarnings.contains( TaskWarning.ZERO_WORK ) )
        warnings.add( new ExceptionRow( details, Filter.ZERO_WORK, "No work",
            TaskWarning.ZERO_WORK.describe( task, outOfDate, format ) ) );
    }
    m_exceptions.addAll( warnings );
  }

  /****************************************** diagnostic *****************************************/
  private static String diagnostic( String reason )
  {
    // ignore the placeholder for dates that have never been calculated
    return reason == null || reason.isBlank() || TaskTiming.NOT_YET_SCHEDULED.equals( reason ) ? null : reason;
  }

  /****************************************** applyFilter ****************************************/
  void applyFilter( Filter category, boolean includeSummaries, String search )
  {
    // filter the retained rows without rebuilding them for every keystroke
    String query = search.strip().toLowerCase( Locale.ROOT );
    m_visible.clear();
    for ( var row : m_exceptions )
    {
      if ( !includeSummaries && row.task().summary() || category != Filter.ALL && row.category() != category )
        continue;
      if ( query.isEmpty() || row.task().label().toLowerCase( Locale.ROOT ).contains( query )
          || row.reason().toLowerCase( Locale.ROOT ).contains( query ) )
        m_visible.add( row );
    }

    setRowCount( m_visible.size() );
    signalTableChanged();
  }

  /**************************************** hasExceptions ****************************************/
  boolean hasExceptions()
  {
    // distinguish an empty schedule result from an empty filtered view
    return !m_exceptions.isEmpty();
  }

  /****************************************** getReason ******************************************/
  String getReason( int row )
  {
    // return the complete explanation for a selected report row
    return row >= 0 && row < m_visible.size() ? m_visible.get( row ).reason() : "";
  }

  /******************************************* getValue ******************************************/
  @Override
  public Object getValue( int dataColumn, int dataRow )
  {
    // provide headings and typed date values for display in the report
    if ( dataColumn == HEADER )
      return dataRow == HEADER ? null : dataRow + 1;
    if ( dataRow == HEADER )
      return HEADINGS[dataColumn];

    var row = m_visible.get( dataRow );
    return switch ( dataColumn )
    {
      case 0 -> row.task().label();
      case 1 -> row.type();
      case 2 -> TaskTiming.statusSummary( row.reason() );
      case 3 -> row.task().start();
      case 4 -> row.task().finish();
      case 5 -> row.category() == Filter.DEADLINE && m_plan.isScheduleOutOfDate() ? null : row.task().deadline();
      default -> throw new IllegalArgumentException( "Unrecognised exception column " + dataColumn );
    };
  }
}
