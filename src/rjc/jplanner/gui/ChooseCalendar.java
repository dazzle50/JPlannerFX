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

package rjc.jplanner.gui;

import java.util.ArrayList;

import rjc.jplanner.plan.calendars.Calendar;
import rjc.jplanner.plan.calendars.Calendars;
import rjc.table.control.ChooseField;

/*************************************************************************************************/
/****************** Control for choosing a plan calendar from a drop-down list *******************/
/*************************************************************************************************/

public class ChooseCalendar extends ChooseField
{
  private final Calendars m_calendars; // live plan choices, refreshed after edits to the calendar table

  /**************************************** constructor ******************************************/
  public ChooseCalendar( Calendars calendars )
  {
    // keep a missing plan default explicit while offering the calendars available to repair it
    super( new Object[] { "No calendars available" } );
    m_calendars = calendars;
    refreshChoices( null );
  }

  /***************************************** getCalendar *****************************************/
  public Calendar getCalendar()
  {
    // return the selected calendar when the plan has calendar choices
    return getSelected() instanceof Calendar calendar ? calendar : null;
  }

  /**************************************** refreshChoices ***************************************/
  public void refreshChoices( Calendar selected )
  {
    // reload choices when returning from the calendar table and preserve an unset default
    var choices = new ArrayList<Object>();
    if ( m_calendars.isEmpty() )
      choices.add( "No calendars available" );
    else if ( selected == null )
      choices.add( "No default calendar" );
    choices.addAll( m_calendars );
    setChoices( choices );
    setSelected( selected );
  }

}
