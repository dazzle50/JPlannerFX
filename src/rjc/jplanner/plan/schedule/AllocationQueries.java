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

import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.NoSuchElementException;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.calendars.Calendar;
import rjc.jplanner.plan.resources.Resource;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/********************** Occupied-time queries against a plan's current result ********************/
/*************************************************************************************************/

public final class AllocationQueries
{
  // one clipped half-open segment during which the row occupies capacity
  public record OccupiedSegment( DateTime start, DateTime end )
  {
  }

  /***************************************** constructor *****************************************/
  private AllocationQueries()
  {
    // keep queries scoped to the plan, its current result and the supplied window
  }

  /***************************************** occupiedRows ****************************************/
  public static AllocationStore.Selection occupiedRows( Plan plan, AllocationStore.Selection rows, long from, long to )
  {
    // prefilter endpoints, then use each effective calendar once per query to test actual occupancy
    requireCurrent( plan, rows.getStore() );
    var candidates = rows.overlappingBounds( from, to );
    var calendars = new IdentityHashMap<Calendar, CalendarWindows>();
    return candidates.retainRows( index ->
    {
      Calendar calendar = effectiveCalendar( plan, candidates.getResource( index ),
          candidates.getResourceParticipantIndex( index ) );
      var windows = calendars.computeIfAbsent( calendar, CalendarWindows::new );
      return windows.hasWorkingTime( Math.max( from, candidates.getStartMillis( index ) ),
          Math.min( to, candidates.getEndMillis( index ) ) );
    } );
  }

  /*************************************** occupiedSegments **************************************/
  public static Iterator<OccupiedSegment> occupiedSegments( Plan plan, AllocationInterval row, long from, long to )
  {
    // capture the result revision so even a prefetched segment cannot outlive changes to the schedule
    AllocationStore store = row.getStore();
    requireCurrent( plan, store );
    if ( from > to )
      throw new IllegalArgumentException( "Allocation window end precedes its start" );

    long revision = plan.getScheduleRevision();
    long start = Math.max( from, row.getStartMillis() );
    long end = Math.min( to, row.getEndMillis() );
    CalendarWindows.WorkingCursor cursor = start < end
        ? new CalendarWindows( effectiveCalendar( plan, row.getResource(), row.getResourceParticipantIndex() ) )
            .cursor( start, end )
        : null;

    return new Iterator<>()
    {
      private CalendarWindows.Segment m_next; // prefetched next working segment

      @Override
      public boolean hasNext()
      {
        // validate the result before returning a cached answer or advancing the calendar
        requireCurrent( plan, store );
        if ( plan.getScheduleRevision() != revision )
          throw new IllegalStateException( "The schedule changed; start a new occupied-time query" );

        if ( m_next == null && cursor != null )
          m_next = cursor.next();
        return m_next != null;
      }

      @Override
      public OccupiedSegment next()
      {
        // return one clipped piece and leave the following piece for the next read
        if ( !hasNext() )
          throw new NoSuchElementException();

        var segment = new OccupiedSegment( DateTime.ofSerialMilliseconds( m_next.start() ),
            DateTime.ofSerialMilliseconds( m_next.end() ) );
        m_next = null;
        return segment;
      }
    };
  }

  /**************************************** requireCurrent ***************************************/
  private static void requireCurrent( Plan plan, AllocationStore store )
  {
    // exact times require measured results from the installed store and the current plan inputs
    if ( store != plan.getAllocations() || plan.isScheduleOutOfDate()
        || plan.getScheduleOutcome() == ScheduleOutcome.NONE || !plan.hasAllocationResults() )
      throw new IllegalStateException( "Occupied-time queries require the plan's current measured schedule" );
  }

  /*************************************** effectiveCalendar *************************************/
  private static Calendar effectiveCalendar( Plan plan, Resource resource, int participant )
  {
    // Unassigned follows the project calendar independently for each task
    Calendar calendar = participant == 0 ? null : resource.getCalendar();
    return calendar == null ? plan.getDefaultCalendar() : calendar;
  }
}
