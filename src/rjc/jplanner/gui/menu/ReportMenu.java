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

package rjc.jplanner.gui.menu;

import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import rjc.jplanner.gui.PlanContext;

/*************************************************************************************************/
/*************************** Report menu for main application menu bar ***************************/
/*************************************************************************************************/

public class ReportMenu extends Menu
{

  /***************************************** constructor *****************************************/
  public ReportMenu( PlanContext context )
  {
    // construct report menu for main window menu bar
    setText( "Report" );

    var exceptions = new MenuItem( "Schedule Exceptions" );
    exceptions.setOnAction( event -> context.getGui().showScheduleExceptions() );

    var allocations = new MenuItem( "Resource Task Allocations" );
    allocations.setOnAction( event -> context.getGui().showAllocationReport() );

    var availability = new MenuItem( "Resource Availability" );
    availability.setOnAction( event -> context.getGui().showResourceAvailability() );

    getItems().addAll( exceptions, new SeparatorMenuItem(), allocations, availability );
  }

}
