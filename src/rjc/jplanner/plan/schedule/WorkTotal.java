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

/*************************************************************************************************/
/************************** Compensated totals for measured work credits **************************/
/*************************************************************************************************/

final class WorkTotal
{
  private double m_millis;           // credited resource-milliseconds
  private double m_millisCorrection; // rounding error from the previous millisecond addition
  private double m_days;             // credited equivalent resource-days
  private double m_daysCorrection;   // rounding error from the previous day addition

  /****************************************** reset *********************************************/
  void reset( double millis, double days )
  {
    // start a new accumulated interval with its first measured credit
    m_millis = millis;
    m_days = days;
    m_millisCorrection = 0.0;
    m_daysCorrection = 0.0;
  }

  /******************************************* add **********************************************/
  void add( double millis, double days )
  {
    // add measured credits without repeatedly losing small contributions
    double adjustedMillis = millis - m_millisCorrection;
    double nextMillis = m_millis + adjustedMillis;
    m_millisCorrection = ( nextMillis - m_millis ) - adjustedMillis;
    m_millis = nextMillis;

    double adjustedDays = days - m_daysCorrection;
    double nextDays = m_days + adjustedDays;
    m_daysCorrection = ( nextDays - m_days ) - adjustedDays;
    m_days = nextDays;
  }

  /****************************************** getMillis ******************************************/
  double getMillis()
  {
    // return the accumulated resource-milliseconds
    return m_millis;
  }

  /****************************************** getDays ********************************************/
  double getDays()
  {
    // return the accumulated equivalent resource-days
    return m_days;
  }
}
