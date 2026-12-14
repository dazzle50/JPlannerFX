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

package rjc.jplanner.gui.reports;

import java.util.ArrayList;

import javafx.scene.control.ComboBox;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.resources.Resource;

/*************************************************************************************************/
/************************ Resource picker shared by the allocation reports ***********************/
/*************************************************************************************************/

final class ReportResourcePicker extends ComboBox<ReportResourcePicker.ResourceChoice>
{
  // display label bound to a resource identity, with null representing all resources
  record ResourceChoice( Resource resource, String label )
  {
    /***************************************** toString ******************************************/
    @Override
    public String toString()
    {
      // show the label in the picker and its popup
      return label;
    }
  }

  private final boolean m_includeUnassigned; // whether the reserved resource is selectable
  private boolean       m_refreshing;        // whether refreshing labels is replacing choices

  /***************************************** constructor *****************************************/
  ReportResourcePicker( boolean includeUnassigned )
  {
    // configure which resource rows the picker offers
    m_includeUnassigned = includeUnassigned;
  }

  /******************************************** refresh ******************************************/
  void refresh( Plan plan )
  {
    // preserve selection by resource identity when the displayed names or available choices change
    Resource selected = selectedResource();
    var all = new ResourceChoice( null, m_includeUnassigned ? "All resources" : "All named resources" );
    var choices = new ArrayList<ResourceChoice>();
    choices.add( all );
    var next = all;
    for ( int row = m_includeUnassigned ? 0 : 1; row < plan.getResources().size(); row++ )
    {
      Resource resource = plan.getResource( row );
      // older files can leave the reserved Unassigned resource blank
      if ( row != 0 && resource.isBlank() )
        continue;

      var choice = new ResourceChoice( resource, ReportTable.resourceLabel( plan, resource ) );
      choices.add( choice );
      if ( resource == selected )
        next = choice;
    }

    if ( getItems().equals( choices ) )
      return;

    // updating the picker can fire selection events before the new list is installed
    m_refreshing = true;
    try
    {
      getItems().setAll( choices );
      setValue( next );
    }
    finally
    {
      m_refreshing = false;
    }
  }

  /*************************************** selectedResource **************************************/
  Resource selectedResource()
  {
    // return the filter identity independently of the displayed label
    var choice = getValue();
    return choice == null ? null : choice.resource();
  }

  /***************************************** isRefreshing ****************************************/
  boolean isRefreshing()
  {
    // let callers ignore the intermediate events raised while replacing choices
    return m_refreshing;
  }
}
