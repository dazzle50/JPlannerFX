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
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.PriorityQueue;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.calendars.Calendar;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.TaskResources;
import rjc.table.data.types.Date;
import rjc.table.data.types.DateTime;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/******************* On-demand resource availability from retained allocations *******************/
/*************************************************************************************************/

public final class ResourceAvailability
{
  private static final long FIRST = DateTime.MIN_VALUE.toSerialMilliseconds(); // earliest supported boundary
  private static final long LAST  = DateTime.MAX_VALUE.toSerialMilliseconds(); // exclusive last supported boundary
  private static final long DAY   = Time.MILLIS_PER_DAY;                       // elapsed milliseconds in a day

  // available span with constant occupied quantity; open endpoints leave working time unknown
  public record Slot( Resource resource, DateTime start, DateTime end, BigDecimal available, BigDecimal allocated,
      BigDecimal spare, Long workingMillis )
  {
  }

  // next start or release for one allocation's occupied segments
  private static final class AllocationCursor
  {
    private final CalendarWindows.WorkingCursor m_windows;  // lazily clipped working periods of this allocation
    private final BigDecimal                    m_quantity; // occupied capacity while a segment is active
    private CalendarWindows.Segment             m_segment;  // next or active occupied segment
    private long                                m_boundary; // next start or release in serial milliseconds
    private boolean                             m_occupied; // whether this segment has started

    /**************************************** constructor ****************************************/
    AllocationCursor( CalendarWindows.WorkingCursor windows, double quantity )
    {
      // keep the exact decimal capacity used by the spare-capacity sweep
      m_windows = windows;
      m_quantity = BigDecimal.valueOf( quantity );
    }

    /****************************************** advance ******************************************/
    boolean advance()
    {
      // locate the next working start after the preceding segment has released capacity
      m_segment = m_windows.next();
      if ( m_segment == null )
        return false;

      m_boundary = m_segment.start();
      m_occupied = false;
      return true;
    }
  }

  private final Plan                          m_plan;                                                               // plan that owns the schedule being read
  private final AllocationStore               m_store;                                                              // allocation store captured for this report
  private final long                          m_revision;                                                           // revision at which the report was started whether the captured
  private final boolean                       m_measured;                                                           // whether the captured result contains allocation measurements

  private final PriorityQueue<ResourceCursor> m_resources = new PriorityQueue<>( Comparator
      .comparingLong( ( ResourceCursor cursor ) -> cursor.m_start ).thenComparingInt( cursor -> cursor.m_order ) ); // next qualifying segment for each selected resource

  /***************************************** constructor *****************************************/
  public ResourceAvailability( Plan plan, List<Resource> resources, Date from, Date through, BigDecimal minimumSpare,
      TimeSpan minimumWorkingTime )
  {
    // start at the earliest matching row and advance only as the report requests rows
    m_plan = plan;
    m_store = plan.getAllocations();
    m_revision = plan.getScheduleRevision();
    m_measured = plan.hasAllocationResults();
    requireCurrent();
    if ( !hasKnownNamedOccupancy( plan ) )
      throw new IllegalStateException( "Resource availability requires measured allocations for assigned tasks" );

    long first = from == null ? FIRST : from.getEpochDay() * DAY;
    long last = through == null ? LAST : ( through.getEpochDay() + 1L ) * DAY;
    if ( first >= last )
      throw new IllegalArgumentException( "Through date precedes From date" );

    long minimumMillis = minimumWorkingMillis( minimumWorkingTime );
    var calendarWindows = new IdentityHashMap<Calendar, CalendarWindows>();
    Resource unassigned = plan.getResources().isEmpty() ? null : plan.getResource( 0 );
    int order = 0;
    for ( var resource : resources )
    {
      // Unassigned rows represent independent usage and never enter the named-resource sweep
      if ( resource == unassigned )
        continue;

      long start = Math.max( first, resource.getStart().toSerialMilliseconds() );
      long end = Math.min( last, resource.getEnd().toSerialMilliseconds() );
      var capacity = BigDecimal.valueOf( resource.getAvailableHundredths(), 2 );
      if ( start >= end || capacity.signum() <= 0 || capacity.compareTo( minimumSpare ) < 0 )
        continue;

      Calendar calendar = resource.getCalendar() == null ? plan.getDefaultCalendar() : resource.getCalendar();
      var windows = calendarWindows.computeIfAbsent( calendar, CalendarWindows::new );

      boolean openStart = from == null && resource.getValue( Resource.FIELD.Start.ordinal() ) == null;
      boolean openEnd = through == null && resource.getValue( Resource.FIELD.End.ordinal() ) == null;
      var cursor = new ResourceCursor( resource, order++, m_store.getAllocations( resource ), windows, start, end,
          openStart, openEnd, capacity, minimumSpare, minimumMillis );
      if ( cursor.advance() )
        m_resources.add( cursor );
    }
  }

  /************************************* hasKnownNamedOccupancy **********************************/
  public static boolean hasKnownNamedOccupancy( Plan plan )
  {
    // a complete result without assignments establishes zero named-resource use even without a measured store
    return plan.hasAllocationResults() || plan.getTasks().stream().noneMatch(
        task -> !task.isBlank() && task.getValue( Task.FIELD.Resources.ordinal() ) instanceof TaskResources );
  }

  /******************************************** next *********************************************/
  public Slot next()
  {
    // merge resource streams by start time, using resource order to break equal-start ties
    requireCurrent();
    var cursor = m_resources.poll();
    if ( cursor == null )
      return null;

    Slot slot = cursor.m_slot;
    if ( cursor.advance() )
      m_resources.add( cursor );
    return slot;
  }

  /**************************************** requireCurrent ***************************************/
  private void requireCurrent()
  {
    // check before interpreting calendar data or returning an already prepared summary
    if ( m_plan.isScheduleOutOfDate() || m_plan.getScheduleOutcome() != ScheduleOutcome.COMPLETE
        || m_plan.getAllocations() != m_store || m_plan.getScheduleRevision() != m_revision
        || m_plan.hasAllocationResults() != m_measured )
      throw new IllegalStateException( "Resource availability requires the current complete schedule" );
  }

  /************************************ minimumWorkingMillis *************************************/
  private static long minimumWorkingMillis( TimeSpan span )
  {
    // express the supported working-time units exactly in milliseconds
    if ( span == null )
      return 0;

    long quantity = span.getQuantity();
    return switch ( span.getUnit() )
    {
      case SECONDS -> quantity * Time.MILLIS_PER_SECOND;
      case MINUTES -> quantity * ( Time.MILLIS_PER_MINUTE / 100 );
      case HOURS -> quantity * ( Time.MILLIS_PER_HOUR / 100 );
      default -> throw new IllegalArgumentException( "Enter minimum working time in seconds, minutes or hours" );
    };
  }

  // merges a resource's retained allocation events with its working calendar
  private static final class ResourceCursor
  {
    private final Resource                        m_resource;                       // resource contributing these rows
    private final int                             m_order;                          // order for equally early starts
    private final AllocationStore.Selection       m_allocations;                    // retained rows ordered by start
    private final CalendarWindows                 m_calendar;                       // working windows used to clip occupied segments
    private final long                            m_end;                            // upper report and resource bound
    private final boolean                         m_openStart;                      // lower bound is open if work extends to the start of the timeline
    private final boolean                         m_openEnd;                        // upper bound is open if work extends to the end of the timeline
    private final BigDecimal                      m_capacity;                       // configured working capacity
    private final BigDecimal                      m_minimumSpare;                   // minimum spare quantity retained by the filter
    private final long                            m_minimumMillis;                  // working time required per finite row
    private final PriorityQueue<AllocationCursor> m_events    = new PriorityQueue<>(
        Comparator.comparingLong( cursor -> cursor.m_boundary ) );                  // next event for each admitted allocation
    private int                                   m_next;                           // index of the next allocation start to process
    private long                                  m_position;                       // current allocation boundary
    private BigDecimal                            m_allocated = BigDecimal.ZERO;    // quantity occupied at the current boundary
    private long                                  m_start;                          // start of the next published slot, used for sorting
    private Slot                                  m_slot;                           // next published slot for this resource

    /**************************************** constructor ****************************************/
    ResourceCursor( Resource resource, int order, AllocationStore.Selection allocations, CalendarWindows calendar,
        long start, long end, boolean openStart, boolean openEnd, BigDecimal capacity, BigDecimal minimumSpare,
        long minimumMillis )
    {
      // initialise the sweep within the requested and configured availability dates
      m_resource = resource;
      m_order = order;
      m_allocations = allocations;
      m_calendar = calendar;
      m_position = start;
      m_end = end;
      m_openStart = openStart;
      m_openEnd = openEnd;
      m_capacity = capacity;
      m_minimumSpare = minimumSpare;
      m_minimumMillis = minimumMillis;
    }

    /****************************************** advance ******************************************/
    boolean advance()
    {
      // emit the next constant-quantity span with enough spare capacity and working time
      if ( showUnallocatedPrefix() )
        return true;

      while ( m_position < m_end )
      {
        long start = m_position;
        updateOccupancy();
        BigDecimal allocated = m_allocated;
        do
        {
          m_position = nextBoundary();
          if ( m_position == m_end )
            break;
          updateOccupancy();
        }
        while ( allocated.compareTo( m_allocated ) == 0 );

        BigDecimal spare = m_capacity.subtract( allocated );
        if ( spare.signum() <= 0 || spare.compareTo( m_minimumSpare ) < 0 )
          continue;

        // after the last release, show unbounded repeating shifts using the allocation boundary
        if ( m_openEnd && m_position == LAST && allocated.signum() == 0 && m_calendar.hasRecurringShifts()
            && showOpenUnallocatedRow( start, m_position ) )
          return true;

        var work = m_calendar.summarize( start, m_position );
        if ( work == null )
          continue;

        // a continuously working calendar can also reach either end of the supported timeline
        DateTime first = work.start() == FIRST && m_openStart && m_calendar.isContinuous() ? null
            : DateTime.ofSerialMilliseconds( work.start() );
        DateTime last = work.end() == LAST && m_openEnd && m_calendar.isContinuous() ? null
            : DateTime.ofSerialMilliseconds( work.end() );
        boolean open = first == null || last == null;
        if ( open || work.millis() >= m_minimumMillis )
        {
          m_start = work.start();
          m_slot = new Slot( m_resource, first, last, m_capacity, allocated, spare, open ? null : work.millis() );
          return true;
        }
      }
      return false;
    }

    /************************************* showUnallocatedPrefix ***********************************/
    private boolean showUnallocatedPrefix()
    {
      // represent unbounded repeating shifts before the first allocation as one calendar-governed row
      if ( m_position != FIRST || !m_openStart || !m_calendar.hasRecurringShifts() )
        return false;

      long end = m_allocations.size() == 0 ? m_end : Math.min( m_end, m_allocations.getStartMillis( 0 ) );
      return showOpenUnallocatedRow( FIRST, end );
    }

    /************************************* showOpenUnallocatedRow **********************************/
    private boolean showOpenUnallocatedRow( long start, long end )
    {
      // require some working time but keep the exact allocation boundary of the open row
      if ( start >= end || !m_calendar.hasWorkingTime( start, end ) )
        return false;

      // open rows pass any finite duration filter
      m_position = end;
      m_start = start;
      DateTime startDate = start == FIRST && m_openStart ? null : DateTime.ofSerialMilliseconds( start );
      DateTime endDate = end == LAST && m_openEnd ? null : DateTime.ofSerialMilliseconds( end );
      m_slot = new Slot( m_resource, startDate, endDate, m_capacity, BigDecimal.ZERO, m_capacity, null );
      return true;
    }

    /************************************** updateOccupancy **************************************/
    private void updateOccupancy()
    {
      // admit rows in bound order; clip each lazy segment stream to the rest of the report
      while ( m_next < m_allocations.size() && m_allocations.getStartMillis( m_next ) <= m_position )
      {
        long end = Math.min( m_end, m_allocations.getEndMillis( m_next ) );
        if ( end > m_position )
        {
          var cursor = new AllocationCursor( m_calendar.cursor( m_position, end ),
              m_allocations.getQuantity( m_next ) );
          if ( cursor.advance() )
            m_events.add( cursor );
        }
        m_next++;
      }

      // batch starts and releases at this instant, including resumed segments from earlier rows
      while ( !m_events.isEmpty() && m_events.peek().m_boundary == m_position )
      {
        var cursor = m_events.remove();
        if ( cursor.m_occupied )
        {
          m_allocated = m_allocated.subtract( cursor.m_quantity );
          if ( cursor.advance() )
            m_events.add( cursor );
        }
        else
        {
          m_allocated = m_allocated.add( cursor.m_quantity );
          cursor.m_boundary = cursor.m_segment.end();
          cursor.m_occupied = true;
          m_events.add( cursor );
        }
      }
    }

    /*************************************** nextBoundary ****************************************/
    private long nextBoundary()
    {
      // locate the first start, release or report boundary after the current instant
      long next = m_end;
      if ( m_next < m_allocations.size() )
        next = Math.min( next, m_allocations.getStartMillis( m_next ) );
      if ( !m_events.isEmpty() )
        next = Math.min( next, m_events.peek().m_boundary );
      return next;
    }
  }
}
