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

package rjc.jplanner.gui.editors;

import rjc.jplanner.gui.TimeSpanField;
import rjc.table.view.editor.AbstractCellEditor;

/*************************************************************************************************/
/******************************* Table cell editor for Time-Spans ********************************/
/*************************************************************************************************/

public class EditorTimeSpan extends AbstractCellEditor
{
  private final TimeSpanField m_editor; // time-span editor

  /**************************************** constructor ******************************************/
  public EditorTimeSpan()
  {
    // create the shared editor for duration and rounding inputs
    this( new TimeSpanField() );
  }

  /**************************************** constructor ******************************************/
  private EditorTimeSpan( TimeSpanField editor )
  {
    // use the supplied time-span control as the table editor
    m_editor = editor;
    setControl( m_editor );
  }

  /****************************************** forWork ********************************************/
  public static EditorTimeSpan forWork()
  {
    // create the editor for an entered work target
    return new EditorTimeSpan( TimeSpanField.forWork() );
  }

  /******************************************* getValue ******************************************/
  @Override
  public Object getValue()
  {
    // get editor time-span value
    return m_editor.getTimeSpan();
  }

  /******************************************* setValue ******************************************/
  @Override
  public void setValue( Object value )
  {
    // pass optional time-spans and opening keystrokes through to the control
    m_editor.setValue( value );
  }

  /******************************************* isError *******************************************/
  @Override
  public Boolean isError()
  {
    // reject invalid text even if the shared status has been cleared
    return !m_editor.isValueValid() || super.isError();
  }

  /***************************************** isValueValid ****************************************/
  @Override
  public boolean isValueValid( Object value )
  {
    // allow any value to start the editing process
    return true;
  }
}
