/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,        *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.commands;

import rjc.jplanner.gui.PlanContext;
import rjc.jplanner.gui.resources.ResourcesData;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.resources.Resource.FIELD;
import rjc.jplanner.plan.resources.Resource.InitialsInputs;
import rjc.table.undo.IUndoCommand;

/*************************************************************************************************/
/****************************** Undo resource initials and availability **************************/
/*************************************************************************************************/

public final class CommandResourceInitials implements IUndoCommand
{
  private final ResourcesData  m_data;     // resource table that owns the edit
  private final int            m_row;      // original model row
  private final Resource       m_resource; // resource identity retained by history
  private final InitialsInputs m_before;   // inputs before the initials edit
  private final InitialsInputs m_after;    // inputs after activation or clearing

  /**************************************** constructor ******************************************/
  public CommandResourceInitials( ResourcesData data, int row, Object value )
  {
    // validate the user edit normally, then save its side effects for exact replay
    m_data = data;
    m_row = row;
    m_resource = ( (PlanContext) data.getUserData() ).getPlan().getResource( row );
    m_before = m_resource.getInitialsInputs();
    String problem = data.setValue( FIELD.Initials.ordinal(), row, value );
    m_after = problem == null ? m_resource.getInitialsInputs() : m_before;
  }

  /******************************************** undo *********************************************/
  @Override
  public void undo()
  {
    // restore inputs without applying activation defaults
    m_data.restoreInitialsInputs( m_row, m_resource, m_before );
  }

  /******************************************** redo *********************************************/
  @Override
  public void redo()
  {
    // replay the exact inputs produced by the original edit
    m_data.restoreInitialsInputs( m_row, m_resource, m_after );
  }

  /******************************************* isValid ********************************************/
  @Override
  public boolean isValid()
  {
    // only genuine changes belong in history
    return !m_before.equals( m_after );
  }

  /******************************************** text *********************************************/
  @Override
  public String text()
  {
    // describe the initials edit in the undo menu
    return "Initials " + m_row + " = " + m_after.initials();
  }
}
