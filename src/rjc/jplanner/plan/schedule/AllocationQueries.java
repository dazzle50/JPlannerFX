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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.calendars.Calendar;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.tasks.Task;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/************************* Allocation queries against a plan's current result ********************/
/*************************************************************************************************/

public final class AllocationQueries
{
  // one clipped half-open segment during which the row occupies capacity
  public record OccupiedSegment( DateTime start, DateTime end )
  {
  }

  // one half-open span of positive combined named-resource capacity, in serial milliseconds
  public record AllocationSpan( long start, long end, double quantity )
  {
  }

  // combined allocation levels for display; gaps between spans have zero allocation
  public record TaskAllocationProfile( List<AllocationSpan> spans, double peak )
  {
    /**************************************** constructor ******************************************/
    public TaskAllocationProfile
    {
      // retain an immutable snapshot of the measured spans
      spans = List.copyOf( spans );
    }
  }

  // change in the displayed allocation total at one boundary
  private record AllocationEvent( long time, BigDecimal change )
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
    // test row bounds before consulting the effective calendar, then retain only occupied rows
    requireCurrent( plan, rows.getStore() );
    if ( from >= to )
      return rows.overlappingBounds( from, to );

    var calendars = new IdentityHashMap<Calendar, CalendarWindows>();
    return rows.retainRows( index ->
    {
      long start = Math.max( from, rows.getStartMillis( index ) );
      long end = Math.min( to, rows.getEndMillis( index ) );
      if ( start >= end )
        return false;

      Calendar calendar = effectiveCalendar( plan, rows.getResource( index ),
          rows.getResourceParticipantIndex( index ) );
      var windows = calendars.computeIfAbsent( calendar, CalendarWindows::new );
      return windows.hasWorkingTime( start, end );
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

  /********************************* taskAllocationDisplayProfile ********************************/
  public static TaskAllocationProfile taskAllocationDisplayProfile( Plan plan, Task task, long from, long to )
  {
    // use the stored allocation levels and carry them only across closures of the resource calendar
    var rows = plan.getAllocations( task );
    requireCurrent( plan, rows.getStore() );
    if ( from > to )
      throw new IllegalArgumentException( "Allocation window end precedes its start" );

    var displayStart = task.getDisplayStart();
    var displayEnd = task.getDisplayEnd();
    if ( displayStart == null || displayEnd == null )
      return new TaskAllocationProfile( List.of(), 0.0 );

    from = Math.max( from, displayStart.toSerialMilliseconds() );
    to = Math.min( to, displayEnd.toSerialMilliseconds() );
    if ( from >= to )
      return new TaskAllocationProfile( List.of(), 0.0 );

    var calendars = new IdentityHashMap<Calendar, CalendarWindows>();
    var nextStarts = new IdentityHashMap<Resource, Long>();
    var events = new ArrayList<AllocationEvent>();

    // visit rows in reverse so carrying a level cannot overlap the next row for the same resource
    for ( int index = rows.size() - 1; index >= 0; index-- )
    {
      int participant = rows.getResourceParticipantIndex( index );
      long start = rows.getStartMillis( index );
      if ( participant == 0 || start >= to )
        continue;

      var resource = rows.getResource( index );
      Long nextStart = nextStarts.put( resource, start );
      long carryLimit = Math.min( to, resource.getEnd().toSerialMilliseconds() );
      if ( nextStart != null )
        carryLimit = Math.min( carryLimit, nextStart );

      // an availability end is a change to usable capacity, even during a calendar closure
      long end = rows.getEndMillis( index );
      if ( end < carryLimit && carryLimit > from )
      {
        var calendar = effectiveCalendar( plan, resource, participant );
        var windows = calendars.computeIfAbsent( calendar, CalendarWindows::new );
        end = windows.firstWorkingInstant( end, carryLimit );
      }

      start = Math.max( from, start );
      end = Math.min( to, end );
      if ( start < end )
      {
        var quantity = BigDecimal.valueOf( rows.getQuantity( index ) );
        events.add( new AllocationEvent( start, quantity ) );
        events.add( new AllocationEvent( end, quantity.negate() ) );
      }
    }

    return summarize( events );
  }

  /****************************************** summarize ******************************************/
  private static TaskAllocationProfile summarize( List<AllocationEvent> events )
  {
    // batch coincident boundaries so a handoff cannot create a transient peak or split an equal span
    events.sort( Comparator.comparingLong( AllocationEvent::time ) );
    var spans = new ArrayList<AllocationSpan>();
    var quantity = BigDecimal.ZERO;
    var peak = BigDecimal.ZERO;
    long start = 0L;
    int index = 0;
    while ( index < events.size() )
    {
      long time = events.get( index ).time();
      var next = quantity;
      do
        next = next.add( events.get( index++ ).change() );
      while ( index < events.size() && events.get( index ).time() == time );

      if ( next.compareTo( quantity ) != 0 )
      {
        if ( quantity.signum() > 0 )
          spans.add( new AllocationSpan( start, time, quantity.doubleValue() ) );
        start = time;
        quantity = next;
        peak = peak.max( quantity );
      }
    }

    return new TaskAllocationProfile( spans, peak.doubleValue() );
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
