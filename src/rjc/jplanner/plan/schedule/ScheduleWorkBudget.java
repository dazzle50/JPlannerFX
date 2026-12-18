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

import java.util.Locale;

import rjc.jplanner.plan.schedule.TaskDateCalculation.TaskFailure;

/*************************************************************************************************/
/************************ Work limits shared by a schedule and its replays ***********************/
/*************************************************************************************************/

final class ScheduleWorkBudget
{
  private static final int MAX_INTERVAL_WORK       = 1_000_000;         // allocation measurements and exact arithmetic work allowed

  private final long       m_calendarLimit;                             // calendar-date visits allowed for the run
  private long             m_remainingDates;                            // calendar-date visits still available
  private int              m_remainingIntervalWork = MAX_INTERVAL_WORK; // interval work still available
  private String           m_stopReason;                                // first reason the run could not complete

  /***************************************** constructor *****************************************/
  ScheduleWorkBudget( long calendarLimit )
  {
    // start the run with its full calendar and interval allowances
    m_calendarLimit = calendarLimit;
    m_remainingDates = calendarLimit;
  }

  /*************************************** forkRemaining *****************************************/
  ScheduleWorkBudget forkRemaining()
  {
    // optional replays can spend the remaining allowance without invalidating the already staged fallback
    var budget = new ScheduleWorkBudget( m_remainingDates );
    budget.m_remainingIntervalWork = m_remainingIntervalWork;
    return budget;
  }

  /************************************** reserveCalendarVisit ***********************************/
  void reserveCalendarVisit()
  {
    // refuse the visit before reading a calendar date beyond the shared allowance
    if ( m_remainingDates == 0 )
    {
      if ( m_stopReason == null )
        recordStopReason(
            String.format( Locale.ROOT, "Calculation limit reached after %,d calendar date visits", m_calendarLimit ) );
      throw new TaskFailure( m_stopReason );
    }
    m_remainingDates--;
  }

  /************************************* reserveIntervalWork *************************************/
  void reserveIntervalWork( int count )
  {
    // admit the requested work before any of the interval is committed
    if ( count > m_remainingIntervalWork )
    {
      if ( m_stopReason == null )
        recordStopReason(
            String.format( Locale.ROOT, "Calculation limit reached after %,d allocation interval measurements",
                MAX_INTERVAL_WORK - m_remainingIntervalWork ) );
      m_remainingIntervalWork = 0;
      throw new TaskFailure( m_stopReason );
    }
    m_remainingIntervalWork -= count;
  }

  /*************************************** getCalendarVisits *************************************/
  long getCalendarVisits()
  {
    // report the calendar visits charged to the run
    return m_calendarLimit - m_remainingDates;
  }

  /**************************************** getIntervalWork **************************************/
  int getIntervalWork()
  {
    // report the interval work charged to the run
    return MAX_INTERVAL_WORK - m_remainingIntervalWork;
  }

  /**************************************** getStopReason ****************************************/
  String getStopReason()
  {
    // return the first reason the run could not complete, if any
    return m_stopReason;
  }

  /*************************************** recordStopReason **************************************/
  void recordStopReason( String reason )
  {
    // keep the original reason if a later stage also reaches a limit
    if ( m_stopReason == null )
      m_stopReason = reason;
  }
}
