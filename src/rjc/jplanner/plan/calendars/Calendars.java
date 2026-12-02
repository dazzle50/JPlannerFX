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

package rjc.jplanner.plan.calendars;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;

import rjc.jplanner.Main;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.days.DayType;
import rjc.table.Utils;
import rjc.table.data.types.Date;

/*************************************************************************************************/
/************************** Holds the complete list of plan calendars ****************************/
/*************************************************************************************************/

public class Calendars extends ArrayList<Calendar>
{
  private static final long   serialVersionUID = Main.VERSION.hashCode();

  private WeakReference<Plan> m_weakPlan;

  /**************************************** constructor ******************************************/
  public Calendars( Plan plan )
  {
    // hold plan weakly so does not prevent garbage collection of plan
    m_weakPlan = new WeakReference<>( plan );
  }

  /***************************************** initialise ******************************************/
  public void initialise()
  {
    // these day-types should reflect the default created in DayTypes initialise()
    var plan = m_weakPlan.get();
    DayType nonWorking = plan.getDayType( 0 );
    DayType working = plan.getDayType( 1 );
    // DayType shortDay = plan.getDayType( 2 );
    // DayType evening = plan.getDayType( 3 );
    DayType fullTime = plan.getDayType( 4 );

    // initialise list with default calendars
    clear();
    Date anchor = Date.of( 2000, 1, 1 );
    add( new Calendar( "Standard", anchor, nonWorking, nonWorking, working, working, working, working, working ) );
    getLast().addException( 1, 1, 2026, nonWorking );
    getLast().addException( 3, 4, 2026, nonWorking );
    getLast().addException( 6, 4, 2026, nonWorking );
    getLast().addException( 4, 5, 2026, nonWorking );
    getLast().addException( 25, 5, 2026, nonWorking );
    getLast().addException( 31, 8, 2026, nonWorking );
    getLast().addException( 25, 12, 2026, nonWorking );
    getLast().addException( 28, 12, 2026, nonWorking );

    anchor = Date.of( 2025, 1, 1 );
    add( new Calendar( "Full time", anchor, fullTime ) );
  }

  /****************************************** setValue *******************************************/
  public String setValue( int calendarIndex, int field, Object newValue, boolean commit )
  {
    // validate or apply a calendar field change and track whether it makes retained results stale

    // reject duplicate calendar names
    if ( field == Calendar.FIELD.Name.ordinal() )
    {
      String newName = newValue == null ? "" : Utils.clean( newValue.toString() );
      for ( int index = 0; index < size(); index++ )
        if ( index != calendarIndex && newName.equals( get( index ).getName() ) )
          return "Name not unique (clash with calendar " + ( index + 1 ) + ")";
    }

    // exceptions must refer to the actual plan-owned day types, not copies with matching names
    if ( field == Calendar.FIELD.Exceptions.ordinal() && newValue instanceof Map<?, ?> exceptions )
      for ( var value : exceptions.values() )
        if ( !( value instanceof DayType day ) || m_weakPlan.get().getDayTypes().indexOf( day ) < 0 )
          return "Exception day type does not belong to this plan";

    Calendar calendar = get( calendarIndex );
    Plan plan = m_weakPlan.get();
    if ( !commit || field == Calendar.FIELD.Name.ordinal() || plan.getScheduleOutcome() == Plan.ScheduleOutcome.NONE
        || plan.isScheduleOutOfDate() )
      return calendar.setValue( field, newValue, commit );

    // compare contents before the calendar mutates its live exception map
    Object before = calendar.getValue( field );
    if ( field == Calendar.FIELD.Cycle.ordinal() )
      before = calendar.getNormals();
    else if ( field == Calendar.FIELD.Exceptions.ordinal() )
      before = calendar.getExceptions();
    boolean changed = !Objects.equals( before, newValue );
    String problem = calendar.setValue( field, newValue, true );
    if ( changed && problem == null )
      plan.markScheduleOutOfDate();
    return problem;
  }

}
