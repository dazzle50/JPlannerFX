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
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.TreeMap;
import java.util.stream.Stream;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.calendars.Calendar;
import rjc.jplanner.plan.days.DayType;
import rjc.jplanner.plan.resources.Resource;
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
    /****************************************** hasGaps *******************************************/
    public boolean hasGaps()
    {
      // a finite summary can expand when calendar breaks fall inside its boundaries
      return workingMillis != null && workingMillis < end.toSerialMilliseconds() - start.toSerialMilliseconds();
    }
  }

  // one uninterrupted working period in a finite availability span
  public record Shift( DateTime start, DateTime end )
  {
  }

  // half-open time segment in serial milliseconds
  private record Segment( long start, long end )
  {
  }

  // first and last working boundaries and total working time of a finite span
  private record WorkingSummary( long start, long end, long millis )
  {
  }

  // allocation already in effect, ordered by when it releases capacity
  private record Release( long end, BigDecimal quantity )
  {
  }

  private final PriorityQueue<ResourceCursor>              m_resources = new PriorityQueue<>( Comparator
      .comparingLong( ( ResourceCursor cursor ) -> cursor.m_start ).thenComparingInt( cursor -> cursor.m_order ) );
  // next qualifying segment for each selected resource
  private final IdentityHashMap<Resource, CalendarWindows> m_calendars = new IdentityHashMap<>();
  // compiled calendars for expanding rows from this search

  /***************************************** constructor *****************************************/
  public ResourceAvailability( Plan plan, List<Resource> resources, Date from, Date through, BigDecimal minimumSpare,
      TimeSpan minimumWorkingTime )
  {
    // start at the earliest matching row and advance only as the report requests rows
    long first = from == null ? FIRST : from.getEpochDay() * DAY;
    long last = through == null ? LAST : ( through.getEpochDay() + 1L ) * DAY;
    if ( first >= last )
      throw new IllegalArgumentException( "Through date precedes From date" );

    long minimumMillis = minimumWorkingMillis( minimumWorkingTime );
    var calendarWindows = new IdentityHashMap<Calendar, CalendarWindows>();
    int order = 0;
    for ( var resource : resources )
    {
      long start = Math.max( first, resource.getStart().toSerialMilliseconds() );
      long end = Math.min( last, resource.getEnd().toSerialMilliseconds() );
      var capacity = BigDecimal.valueOf( resource.getAvailableHundredths(), 2 );
      if ( start >= end || capacity.signum() <= 0 || capacity.compareTo( minimumSpare ) < 0 )
        continue;

      Calendar calendar = resource.getCalendar() == null ? plan.getDefaultCalendar() : resource.getCalendar();
      var windows = calendarWindows.computeIfAbsent( calendar, CalendarWindows::new );
      m_calendars.put( resource, windows );

      boolean openStart = from == null && resource.getValue( Resource.FIELD.Start.ordinal() ) == null;
      boolean openEnd = through == null && resource.getValue( Resource.FIELD.End.ordinal() ) == null;
      var cursor = new ResourceCursor( resource, order++, plan.getAllocations( resource ), windows, start, end,
          openStart, openEnd, capacity, minimumSpare, minimumMillis );
      if ( cursor.advance() )
        m_resources.add( cursor );
    }
  }

  /******************************************** next *********************************************/
  public Slot next()
  {
    // merge resource streams by start time, using resource order to break equal-start ties
    var cursor = m_resources.poll();
    if ( cursor == null )
      return null;

    Slot slot = cursor.m_slot;
    if ( cursor.advance() )
      m_resources.add( cursor );
    return slot;
  }

  /******************************************* shifts ********************************************/
  public Iterator<Shift> shifts( Slot slot )
  {
    // walk this row's exact working periods only as the report displays them
    if ( slot.workingMillis() == null )
      return Collections.emptyIterator();

    var work = new WorkingCursor( m_calendars.get( slot.resource() ), slot.start().toSerialMilliseconds(),
        slot.end().toSerialMilliseconds() );
    return Stream.generate( () ->
    {
      var piece = work.next();
      return piece == null ? null
          : new Shift( DateTime.ofSerialMilliseconds( piece.start() ), DateTime.ofSerialMilliseconds( piece.end() ) );
    } ).takeWhile( Objects::nonNull ).iterator();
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
    private final Resource                  m_resource;                       // resource contributing these rows
    private final int                       m_order;                          // order for equally early starts
    private final AllocationStore.Selection m_allocations;                    // retained rows ordered by start
    private final CalendarWindows           m_calendar;                       // working windows used to clip occupied segments
    private final long                      m_end;                            // upper report and resource bound
    private final boolean                   m_openStart;                      // lower bound is open if work extends to the start of the timeline
    private final boolean                   m_openEnd;                        // upper bound is open if work extends to the end of the timeline
    private final BigDecimal                m_capacity;                       // configured working capacity
    private final BigDecimal                m_minimumSpare;                   // minimum spare quantity retained by the filter
    private final long                      m_minimumMillis;                  // working time required per finite row
    private final PriorityQueue<Release>    m_releases  = new PriorityQueue<>(
        Comparator.comparingLong( Release::end ) );
    // allocations in effect, ordered by their exclusive end
    private int                             m_next;                           // index of the next allocation start to process
    private long                            m_position;                       // current allocation boundary
    private BigDecimal                      m_allocated = BigDecimal.ZERO;    // quantity occupied at the current boundary
    private long                            m_start;                          // start of the next published slot, used for sorting
    private Slot                            m_slot;                           // next published slot for this resource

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

        var work = new WorkingCursor( m_calendar, start, m_position ).summarize();
        if ( work == null )
          continue;

        // a continuously working calendar can also reach either end of the supported timeline
        DateTime first = work.start() == FIRST && m_openStart && m_calendar.m_continuous ? null
            : DateTime.ofSerialMilliseconds( work.start() );
        DateTime last = work.end() == LAST && m_openEnd && m_calendar.m_continuous ? null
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
      if ( start >= end || new WorkingCursor( m_calendar, start, end ).nextPiece() == null )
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
      // batch releases and starts at the same instant before measuring spare capacity
      while ( !m_releases.isEmpty() && m_releases.peek().end() <= m_position )
        m_allocated = m_allocated.subtract( m_releases.remove().quantity() );

      while ( m_next < m_allocations.size() && m_allocations.getStartMillis( m_next ) <= m_position )
      {
        long end = m_allocations.getEndMillis( m_next );
        if ( end > m_position )
        {
          // retain decimal quantities exactly, including finer quantities read from a saved plan
          var quantity = BigDecimal.valueOf( m_allocations.getQuantity( m_next ) );
          m_allocated = m_allocated.add( quantity );
          m_releases.add( new Release( end, quantity ) );
        }
        m_next++;
      }
    }

    /*************************************** nextBoundary ****************************************/
    private long nextBoundary()
    {
      // locate the first start, release or report boundary after the current instant
      long next = m_end;
      if ( m_next < m_allocations.size() )
        next = Math.min( next, m_allocations.getStartMillis( m_next ) );
      if ( !m_releases.isEmpty() )
        next = Math.min( next, m_releases.peek().end() );
      return next;
    }
  }

  // compiled repeating work periods and dated exceptions, independent of the requested range
  private static final class CalendarWindows
  {
    private final long                        m_anchor;                         // first day of the calendar cycle
    private final long                        m_cycle;                          // elapsed length of the calendar cycle
    private final List<Segment>               m_normal     = new ArrayList<>(); // normal periods relative to the cycle anchor
    private final NavigableMap<Long, DayType> m_exceptions = new TreeMap<>();   // exceptions by start of day
    private final boolean                     m_continuous;                     // the normal cycle is working around the clock
    private final long                        m_cycleMillis;                    // working milliseconds in one normal cycle

    /**************************************** constructor ****************************************/
    CalendarWindows( Calendar calendar )
    {
      // merge touching normal periods, including periods that meet across the cycle boundary
      m_anchor = calendar.getAnchor().getEpochDay() * DAY;
      var days = calendar.getNormals();
      m_cycle = days.size() * DAY;
      for ( int day = 0; day < days.size(); day++ )
        for ( var period : days.get( day ).getWorkPeriods() )
        {
          long start = day * DAY + period.getStart().toMillisecondsOfDay();
          long end = day * DAY + period.getEnd().toMillisecondsOfDay();
          if ( !m_normal.isEmpty() && m_normal.getLast().end() >= start )
            m_normal.add( new Segment( m_normal.removeLast().start(), end ) );
          else
            m_normal.add( new Segment( start, end ) );
        }

      m_continuous = m_normal.size() == 1 && m_normal.getFirst().start() == 0 && m_normal.getFirst().end() == m_cycle;
      if ( m_normal.size() > 1 && m_normal.getFirst().start() == 0 && m_normal.getLast().end() == m_cycle )
      {
        var first = m_normal.removeFirst();
        m_normal.add( new Segment( m_normal.removeLast().start(), m_cycle + first.end() ) );
      }

      long working = 0;
      for ( var range : m_normal )
        working += range.end() - range.start();
      m_cycleMillis = working;
      calendar.getExceptions().forEach( ( date, day ) -> m_exceptions.put( date.getEpochDay() * DAY, day ) );
    }

    /************************************* hasRecurringShifts *************************************/
    boolean hasRecurringShifts()
    {
      // continuous availability and exception-only calendars already have finite or open working rows
      return !m_continuous && !m_normal.isEmpty();
    }

    /************************************** nextNormalWindow **************************************/
    Segment nextNormalWindow( long from )
    {
      // locate the normal working period containing or following the requested instant
      long phase = Math.floorMod( from - m_anchor, m_cycle );
      long base = from - phase;
      var last = m_normal.getLast();
      if ( last.end() > m_cycle && phase < last.end() - m_cycle )
        return new Segment( base - m_cycle + last.start(), base - m_cycle + last.end() );

      int first = 0;
      int end = m_normal.size();
      while ( first < end )
      {
        int mid = ( first + end ) / 2;
        if ( m_normal.get( mid ).end() <= phase )
          first = mid + 1;
        else
          end = mid;
      }
      if ( first == m_normal.size() )
      {
        base += m_cycle;
        first = 0;
      }
      var range = m_normal.get( first );
      return new Segment( base + range.start(), base + range.end() );
    }
  }

  // walks or totals the working pieces of one constant-quantity span
  private static final class WorkingCursor
  {
    private final CalendarWindows m_calendar; // compiled calendar for the resource
    private final long            m_end;      // end of the current constant-quantity span
    private long                  m_position; // next instant to examine for working time
    private Segment               m_pending;  // first working piece after the previous gap

    /**************************************** constructor ****************************************/
    WorkingCursor( CalendarWindows calendar, long start, long end )
    {
      // limit working intervals to this constant-quantity segment
      m_calendar = calendar;
      m_position = start;
      m_end = end;
    }

    /******************************************** next *******************************************/
    Segment next()
    {
      // join touching normal and exception periods within the current quantity segment
      Segment first = m_pending == null ? nextPiece() : m_pending;
      if ( first == null )
        return null;

      long end = first.end();
      m_pending = nextPiece();
      while ( m_pending != null && m_pending.start() == end )
      {
        end = m_pending.end();
        m_pending = nextPiece();
      }
      return new Segment( first.start(), end );
    }

    /***************************************** summarize *****************************************/
    WorkingSummary summarize()
    {
      // keep the first and last working boundaries while counting full normal cycles in bulk
      Segment piece = nextPiece();
      if ( piece == null )
        return null;

      long start = piece.start();
      long end = piece.end();
      long working = end - start;
      while ( m_position < m_end )
      {
        var previous = m_calendar.m_exceptions.floorEntry( m_position );
        if ( m_calendar.m_cycleMillis > 0 && ( previous == null || m_position >= previous.getKey() + DAY ) )
        {
          Long exception = m_calendar.m_exceptions.higherKey( m_position );
          long regularEnd = exception == null ? m_end : Math.min( m_end, exception );
          long cycles = ( regularEnd - m_position ) / m_calendar.m_cycle - 1;
          if ( cycles > 0 )
          {
            // leave a complete cycle to recover the last working boundary before any exception or end
            working += cycles * m_calendar.m_cycleMillis;
            m_position += cycles * m_calendar.m_cycle;
          }
        }

        piece = nextPiece();
        if ( piece == null )
          break;
        working += piece.end() - piece.start();
        end = piece.end();
      }
      return new WorkingSummary( start, end, working );
    }

    /***************************************** nextPiece *****************************************/
    private Segment nextPiece()
    {
      // return the next working slice before the next calendar exception or segment end
      while ( m_position < m_end )
      {
        var previous = m_calendar.m_exceptions.floorEntry( m_position );
        if ( previous != null && m_position < previous.getKey() + DAY )
        {
          long dayStart = previous.getKey();
          long dayEnd = Math.min( m_end, dayStart + DAY );
          for ( var period : previous.getValue().getWorkPeriods() )
          {
            long start = Math.max( m_position, dayStart + period.getStart().toMillisecondsOfDay() );
            long end = Math.min( dayEnd, dayStart + period.getEnd().toMillisecondsOfDay() );
            if ( start < end )
            {
              m_position = end;
              return new Segment( start, end );
            }
          }
          m_position = dayEnd;
          continue;
        }

        Long exception = m_calendar.m_exceptions.higherKey( m_position );
        long regularEnd = exception == null ? m_end : Math.min( m_end, exception );
        if ( m_calendar.m_continuous )
        {
          var range = new Segment( m_position, regularEnd );
          m_position = regularEnd;
          return range;
        }
        if ( m_calendar.m_normal.isEmpty() )
        {
          m_position = regularEnd;
          continue;
        }

        var normal = m_calendar.nextNormalWindow( m_position );
        long start = Math.max( m_position, normal.start() );
        long end = Math.min( regularEnd, normal.end() );
        if ( start < end )
        {
          m_position = end;
          return new Segment( start, end );
        }
        m_position = regularEnd;
      }
      return null;
    }
  }
}
