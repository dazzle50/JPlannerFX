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

package rjc.jplanner.gui.calendars;

import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import rjc.jplanner.commands.CommandCalendarSetCycleLength;
import rjc.jplanner.commands.CommandCalendarSetExceptions;
import rjc.jplanner.gui.PlanContext;
import rjc.jplanner.plan.calendars.Calendar.FIELD;
import rjc.table.data.TableData;
import rjc.table.data.types.Date;
import rjc.table.view.TableContextMenu;
import rjc.table.view.TableContextMenu.TableMenuItems;
import rjc.table.view.TableContextMenuBuilder;
import rjc.table.view.TableView;
import rjc.table.view.cell.CellDrawer;
import rjc.table.view.editor.AbstractCellEditor;
import rjc.table.view.editor.EditorChoose;
import rjc.table.view.editor.EditorDate;
import rjc.table.view.editor.EditorInteger;
import rjc.table.view.editor.EditorText;

/*************************************************************************************************/
/******************* Customised table-view for interacting with plan calendars *******************/
/*************************************************************************************************/

public class CalendarsView extends TableView
{

  /**************************************** constructor ******************************************/
  public CalendarsView( TableData data, String name )
  {
    // construct the table view
    super( data, name );

    // set table view properties
    TableContextMenu.disable( this, TableMenuItems.ROW_HIDE, TableMenuItems.ROW_SHOW );
    TableContextMenu.disable( this, TableMenuItems.COLUMN_SORT, TableMenuItems.COLUMN_FILTER_TEXT );

    // customise append wording while retaining the library's actions and popup lifecycle
    TableContextMenu.setBuilder( this, new TableContextMenuBuilder()
    {
      /***************************************** buildMenu ****************************************/
      @Override
      public ContextMenu buildMenu( ContextMenu menu, TableView view, int row, int column )
      {
        // offer Days before exposing calendar insertion, which needs an initial cycle day
        if ( view.getData().getUserData() instanceof PlanContext context
            && context.getPlan().getDayTypes().size() == 0 )
        {
          var item = new MenuItem( "Add a day type in Days" );
          item.setOnAction( event -> context.getGui().showCalendarSetup() );
          menu.getItems().add( item );
          return menu;
        }
        return super.buildMenu( menu, view, row, column );
      }

      /*********************************** getAppendColumnLabel **********************************/
      @Override
      protected String getAppendColumnLabel()
      {
        return "Add new calendar";
      }
    } );
  }

  /******************************************** reset ********************************************/
  @Override
  public void reset()
  {
    // reset table view to custom settings
    super.reset();
    getColumnsAxis().setHeaderNominalSize( 80 );
    getColumnsAxis().setDefaultNominalSize( 140 );
  }

  /**************************************** getCellDrawer ****************************************/
  @Override
  public CellDrawer getCellDrawer()
  {
    // format only the display; keep Date values available to editors and undo
    return new CellDrawer()
    {
      /****************************************** getText ****************************************/
      @Override
      protected String getText()
      {
        if ( value instanceof Date date && view.getData().getUserData() instanceof PlanContext context )
          return date.format( context.getPlan().getDateFormat() );

        return super.getText();
      }
    };
  }

  /**************************************** getCellEditor ****************************************/
  @Override
  public AbstractCellEditor getCellEditor( CellDrawer cell )
  {
    // if cell is disabled (e.g. textPaint is null) then can't edit
    cell.getValueVisual();
    if ( cell.visual.textPaint == null )
      return null;

    // determine editor appropriate for cell
    int field = cell.dataRow > FIELD.Normal.ordinal() ? FIELD.Normal.ordinal() : cell.dataRow;

    switch ( FIELD.values()[field] )
    {
      case Name:
        return new EditorText();

      case Anchor:
        return new EditorDate();

      case Exceptions:
        // return no cell editor so checks such as Delete skip the exceptions cell
        // openEditor opens the dialog only when the user requests an edit
        return null;

      case Cycle:
        var editorInteger = new EditorInteger()
        {
          @Override
          protected boolean commit()
          {
            // push new command on undo-stack to update cycle-length
            TableData data = cell.view.getData();
            int dataColumn = cell.dataColumn;
            var command = new CommandCalendarSetCycleLength( data, dataColumn, (int) getValue() );
            return cell.view.getUndoStack().push( command );
          }
        };
        editorInteger.setRange( 1, 99 );
        editorInteger.setStepPage( 1, 1 );
        return editorInteger;

      default:
        // normals - select day-types
        var days = ( (PlanContext) getData().getUserData() ).getPlan().getDayTypes();
        return new EditorChoose( days.asList().toArray() );
    }
  }

  /***************************************** openEditor ******************************************/
  @Override
  public void openEditor( Object value )
  {
    // if user has requested to edit the exceptions cell, then open the exceptions dialog
    int dataColumn = getColumnsAxis().getDataIndex( getFocusCell().getColumn() );
    int dataRow = getRowsAxis().getDataIndex( getFocusCell().getRow() );
    if ( dataRow == FIELD.Exceptions.ordinal() )
    {
      // open the exceptions dialog for the selected calendar
      if ( dataColumn < 0 || dataColumn >= getData().getColumnCount() )
        return;
      AbstractCellEditor.endEditing();
      var context = (PlanContext) getData().getUserData();
      var plan = context.getPlan();
      var dialog = new CalendarExceptionsDialog( getScene().getWindow(), plan, plan.getCalendar( dataColumn ) );

      dialog.showAndWait().ifPresent( exceptions -> getUndoStack()
          .push( new CommandCalendarSetExceptions( (CalendarsData) getData(), dataColumn, exceptions ) ) );
      requestFocus();
    }

    else
      super.openEditor( value );
  }

}
