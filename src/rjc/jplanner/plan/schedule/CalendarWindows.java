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

import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;

import rjc.jplanner.plan.calendars.Calendar;
import rjc.jplanner.plan.days.DayType;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/***************** Bounded working windows from a calendar's cycle and exceptions ****************/
/*************************************************************************************************/

final class CalendarWindows
{
  private static final long DAY = Time.MILLIS_PER_DAY; // elapsed milliseconds in a day

  // half-open time segment in serial milliseconds
  record Segment( long start, long end )
  {
  }

  // first and last working boundaries and total working time of a finite span
  record WorkingSummary( long start, long end, long millis )
  {
  }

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
    // check for a repeating pattern with both work and breaks
    return !m_continuous && !m_normal.isEmpty();
  }

  /************************************** nextNormalWindow **************************************/
  private Segment nextNormalWindow( long from )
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

  /**************************************** isContinuous *****************************************/
  boolean isContinuous()
  {
    // check whether the normal cycle works around the clock, before applying exceptions
    return m_continuous;
  }

  /*************************************** hasWorkingTime ****************************************/
  boolean hasWorkingTime( long start, long end )
  {
    // stop at the first working piece in the half-open range
    return firstWorkingInstant( start, end ) < end;
  }

  /************************************** firstWorkingInstant ************************************/
  long firstWorkingInstant( long start, long end )
  {
    // return the exclusive end when the bounded search finds no working time
    Segment first = cursor( start, end ).nextPiece();
    return first == null ? end : first.start();
  }

  /******************************************* cursor ********************************************/
  WorkingCursor cursor( long start, long end )
  {
    // create a lazy traversal clipped to the requested serial-millisecond range
    if ( end < start )
      throw new IllegalArgumentException( "Working window end precedes start" );

    return new WorkingCursor( start, end );
  }

  /****************************************** summarize ******************************************/
  WorkingSummary summarize( long start, long end )
  {
    // count elapsed working milliseconds and retain the first and last occupied boundaries
    return cursor( start, end ).summarize();
  }

  // walks or totals the working pieces of one bounded calendar range
  final class WorkingCursor
  {
    private final long m_end;      // exclusive end of the query range
    private long       m_position; // next instant to examine for working time
    private Segment    m_pending;  // first working piece after the previous gap

    /**************************************** constructor ****************************************/
    private WorkingCursor( long start, long end )
    {
      // limit working intervals to the half-open query range
      m_position = start;
      m_end = end;
    }

    /******************************************** next *******************************************/
    Segment next()
    {
      // join touching normal and exception periods within the requested range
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
    private WorkingSummary summarize()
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
        var previous = m_exceptions.floorEntry( m_position );
        if ( m_cycleMillis > 0 && ( previous == null || m_position >= previous.getKey() + DAY ) )
        {
          Long exception = m_exceptions.higherKey( m_position );
          long regularEnd = exception == null ? m_end : Math.min( m_end, exception );
          long cycles = ( regularEnd - m_position ) / m_cycle - 1;
          if ( cycles > 0 )
          {
            // leave a complete cycle to recover the last working boundary before any exception or end
            working += cycles * m_cycleMillis;
            m_position += cycles * m_cycle;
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
        var previous = m_exceptions.floorEntry( m_position );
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

        Long exception = m_exceptions.higherKey( m_position );
        long regularEnd = exception == null ? m_end : Math.min( m_end, exception );
        if ( m_continuous )
        {
          var range = new Segment( m_position, regularEnd );
          m_position = regularEnd;
          return range;
        }
        if ( m_normal.isEmpty() )
        {
          m_position = regularEnd;
          continue;
        }

        var normal = nextNormalWindow( m_position );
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
