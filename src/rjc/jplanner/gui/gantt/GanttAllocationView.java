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

package rjc.jplanner.gui.gantt;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.schedule.AllocationQueries;
import rjc.jplanner.plan.schedule.AllocationQueries.AllocationSpan;
import rjc.jplanner.plan.schedule.AllocationQueries.TaskAllocationProfile;
import rjc.jplanner.plan.schedule.AllocationStore;
import rjc.jplanner.plan.tasks.Task;

/*************************************************************************************************/
/***************** Projects task allocation profiles onto the visible Gantt plot *****************/
/*************************************************************************************************/

final class GanttAllocationView
{
  private static final int MAX_CACHED_SPANS  = 65536; // maximum retained profiles measured in spans
  private static final int OUTLINE_LOOKAHEAD = 4;     // retain off-screen steps within one dash cycle

  // one visible span in canvas coordinates
  record Span( double start, double end, double quantity )
  {
  }

  // visible spans with the peak across the entire task
  record Profile( List<Span> spans, double peak )
  {
  }

  // full-task measurements used even when the detailed profile has been evicted
  private record TaskResolution( double peak, long shortestSpan )
  {
  }

  private final Plan                                         m_plan;                                   // plan bound to the renderer
  private final GanttScale                                   m_scale;                                  // current date-time projection
  private final IdentityHashMap<Task, TaskResolution>        m_resolutions  = new IdentityHashMap<>(); // task measurements in this revision
  private final IdentityHashMap<Task, TaskAllocationProfile> m_profiles     = new IdentityHashMap<>(); // retained full profiles
  private final ArrayDeque<Task>                             m_profileOrder = new ArrayDeque<>();      // oldest profiles first
  private AllocationStore                                    m_store;                                  // store used by the cached profiles
  private long                                               m_revision;                               // revision used by the cached profiles
  private int                                                m_cachedSpans;                            // number of retained spans

  /***************************************** constructor *****************************************/
  GanttAllocationView( Plan plan, GanttScale scale )
  {
    // use the same plan and horizontal scale as the owning renderer
    m_plan = plan;
    m_scale = scale;
  }

  /******************************************* refresh *******************************************/
  void refresh( boolean visible )
  {
    // discard cached task identities when the result changes or the view is turned off
    var store = visible ? m_plan.getAllocations() : null;
    long revision = m_plan.getScheduleRevision();
    if ( m_store == store && m_revision == revision )
      return;

    m_store = store;
    m_revision = revision;
    m_resolutions.clear();
    m_profiles.clear();
    m_profileOrder.clear();
    m_cachedSpans = 0;
  }

  /******************************************* profile *******************************************/
  Profile profile( Task task, double barStart, double barEnd, double width )
  {
    // use the same task-wide peak and projection rule at every scroll position
    long taskStart = task.getDisplayStart().toSerialMilliseconds();
    long taskEnd = task.getDisplayEnd().toSerialMilliseconds();
    long from = Math.max( taskStart, m_scale.milliseconds( -OUTLINE_LOOKAHEAD ) );
    long to = Math.min( taskEnd, m_scale.milliseconds( width + OUTLINE_LOOKAHEAD ) );
    var profile = m_profiles.get( task );
    var resolution = m_resolutions.get( task );
    if ( resolution == null )
    {
      profile = AllocationQueries.taskAllocationDisplayProfile( m_plan, task, taskStart, taskEnd );
      resolution = taskResolution( profile, taskStart, taskEnd );
      m_resolutions.put( task, resolution );
      retainProfile( task, profile );
    }

    if ( resolution.peak() == 0.0 || from >= to )
      return new Profile( List.of(), resolution.peak() );
    if ( profile == null )
      profile = AllocationQueries.taskAllocationDisplayProfile( m_plan, task, from, to );

    double left = Math.max( -OUTLINE_LOOKAHEAD, barStart );
    double right = Math.min( width + OUTLINE_LOOKAHEAD, barEnd );
    var spans = new ArrayList<Span>();
    int firstColumn = (int) Math.floor( left );
    double[] columns = resolution.shortestSpan() < m_scale.getMsPP()
        ? new double[(int) Math.ceil( right ) - firstColumn]
        : null;
    var measured = profile.spans();
    for ( int index = firstEndingAfter( measured, from ); index < measured.size(); index++ )
    {
      var span = measured.get( index );
      if ( span.start() >= to )
        break;

      double start = span.start() <= taskStart ? barStart : Math.max( barStart, m_scale.x( span.start() ) );
      double end = span.end() >= taskEnd ? barEnd : Math.min( barEnd, m_scale.x( span.end() ) );
      if ( end <= start || end <= left || start >= right )
        continue;

      double clippedStart = Math.max( left, start );
      double clippedEnd = Math.min( right, end );
      if ( columns == null )
        spans.add( new Span( clippedStart, clippedEnd, span.quantity() ) );
      else
        addColumnPeaks( columns, firstColumn, clippedStart, clippedEnd, span.quantity() );
    }

    return new Profile( columns == null ? spans : columnSpans( columns, firstColumn, left, right ), resolution.peak() );
  }

  /**************************************** taskResolution ****************************************/
  private static TaskResolution taskResolution( TaskAllocationProfile profile, long start, long end )
  {
    // find the shortest allocation or gap so panning cannot change how steps snap to pixels
    long shortest = Long.MAX_VALUE;
    long previousEnd = start;
    for ( var span : profile.spans() )
    {
      if ( span.start() > previousEnd )
        shortest = Math.min( shortest, span.start() - previousEnd );
      shortest = Math.min( shortest, span.end() - span.start() );
      previousEnd = span.end();
    }
    if ( end > previousEnd )
      shortest = Math.min( shortest, end - previousEnd );

    return new TaskResolution( profile.peak(), shortest );
  }

  /*************************************** retainProfile *****************************************/
  private void retainProfile( Task task, TaskAllocationProfile profile )
  {
    // bound retained span memory; oversized profiles keep their peak and use windowed reads
    int size = profile.spans().size();
    if ( size == 0 || size > MAX_CACHED_SPANS )
      return;

    while ( m_cachedSpans + size > MAX_CACHED_SPANS )
      m_cachedSpans -= m_profiles.remove( m_profileOrder.removeFirst() ).spans().size();

    m_profiles.put( task, profile );
    m_profileOrder.addLast( task );
    m_cachedSpans += size;
  }

  /************************************* firstEndingAfter ****************************************/
  private static int firstEndingAfter( List<AllocationSpan> spans, long from )
  {
    // find the first span whose half-open bounds could intersect the visible window
    int low = 0;
    int high = spans.size();
    while ( low < high )
    {
      int middle = low + ( high - low ) / 2;
      if ( spans.get( middle ).end() <= from )
        low = middle + 1;
      else
        high = middle;
    }
    return low;
  }

  /************************************** addColumnPeaks *****************************************/
  private static void addColumnPeaks( double[] peaks, int first, double start, double end, double quantity )
  {
    // use the highest quantity touching each pixel column
    int afterLast = (int) Math.ceil( end );
    for ( int col = (int) Math.floor( start ); col < afterLast; col++ )
      peaks[col - first] = Math.max( peaks[col - first], quantity );
  }

  /**************************************** columnSpans ******************************************/
  private static List<Span> columnSpans( double[] peaks, int first, double left, double right )
  {
    // merge neighbouring equal-height columns and keep the task endpoints
    var result = new ArrayList<Span>();
    int start = 0;
    while ( start < peaks.length )
    {
      int end = start + 1;
      while ( end < peaks.length && peaks[end] == peaks[start] )
        end++;

      if ( peaks[start] > 0.0 )
        result.add( new Span( Math.max( left, first + start ), Math.min( right, first + end ), peaks[start] ) );
      start = end;
    }
    return result;
  }
}
