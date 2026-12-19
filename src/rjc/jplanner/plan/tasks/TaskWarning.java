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

package rjc.jplanner.plan.tasks;

import rjc.table.data.types.DateTime;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/******************************* Scheduling warnings for a task **********************************/
/*************************************************************************************************/

public enum TaskWarning
{
  ZERO_WORK, DEADLINE_EXCEEDED;

  /****************************************** describe *******************************************/
  public String describe( Task task, boolean outOfDate, String dateTimeFormat )
  {
    // include the scheduled finish when a tooltip has no separate date column
    return describe( task, outOfDate, dateTimeFormat, true );
  }

  /****************************************** describe *******************************************/
  public String describe( Task task, boolean outOfDate, String dateTimeFormat, boolean showFinish )
  {
    // describe the recorded warning using current inputs only while the result is current
    if ( this == ZERO_WORK )
      return outOfDate ? "No work in the last run." : "No work scheduled. Check assignment amounts and availability.";

    DateTime finish = task.getDisplayEnd();
    DateTime deadline = (DateTime) task.getValue( Task.FIELD.Deadline.ordinal() );
    if ( outOfDate || finish == null || deadline == null )
      return "The last schedule missed the deadline.";

    long late = finish.toSerialMilliseconds() - deadline.toSerialMilliseconds();
    String amount = "";
    if ( late > 0 && late % Time.MILLIS_PER_MINUTE == 0 )
    {
      long minutes = late / Time.MILLIS_PER_MINUTE;
      long hours = minutes / 60;
      minutes %= 60;
      amount = hours > 0 ? hours + ( hours == 1 ? " hour " : " hours " ) : "";
      if ( minutes > 0 )
        amount += minutes + ( minutes == 1 ? " minute " : " minutes " );
    }
    String reason = "Finishes " + amount + "late. Due " + warningDate( deadline, dateTimeFormat ) + ".";
    return showFinish ? reason + " Scheduled finish " + warningDate( finish, dateTimeFormat ) + "." : reason;
  }

  /**************************************** warningDate ******************************************/
  private static String warningDate( DateTime date, String dateTimeFormat )
  {
    // keep precision when a date falls between displayed minutes
    return date.getDate().getYear() > 0 && date.toSerialMilliseconds() % Time.MILLIS_PER_MINUTE == 0
        ? date.format( dateTimeFormat )
        : date.toString();
  }
}
