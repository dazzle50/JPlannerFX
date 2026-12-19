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

package rjc.jplanner.gui.resources;

import java.util.ArrayList;
import java.util.List;

import javafx.scene.Node;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import rjc.jplanner.commands.CommandResourceInitials;
import rjc.jplanner.gui.PlanContext;
import rjc.jplanner.plan.resources.Resource.FIELD;
import rjc.table.HashSetInt;
import rjc.table.data.TableData;
import rjc.table.data.types.Date;
import rjc.table.undo.IUndoCommand;
import rjc.table.undo.commands.CommandSetValue;
import rjc.table.view.Colours;
import rjc.table.view.TableContextMenu;
import rjc.table.view.TableContextMenu.TableMenuItems;
import rjc.table.view.TableContextMenuBuilder;
import rjc.table.view.TableView;
import rjc.table.view.axis.TableAxis;
import rjc.table.view.cell.CellDrawer;
import rjc.table.view.editor.AbstractCellEditor;
import rjc.table.view.editor.EditorChoose;
import rjc.table.view.editor.EditorDate;
import rjc.table.view.editor.EditorDouble;
import rjc.table.view.editor.EditorText;

/*************************************************************************************************/
/******************* Customised table-view for interacting with plan resources *******************/
/*************************************************************************************************/

public class ResourcesView extends TableView
{

  /**************************************** constructor ******************************************/
  public ResourcesView( TableData data, String name )
  {
    // construct the table view
    super( data, name );

    // set table view properties
    TableContextMenu.disable( this, TableMenuItems.ROW_SORT, TableMenuItems.ROW_FILTER_TEXT );
    addEventFilter( KeyEvent.KEY_PRESSED, this::checkDeleteKey );

    // customise append wording while retaining the library's actions and popup lifecycle
    TableContextMenu.setBuilder( this, new TableContextMenuBuilder()
    {
      /************************************* getAppendRowLabel ***********************************/
      @Override
      protected String getAppendRowLabel()
      {
        return "Add new resource";
      }
    } );
  }

  /**************************************** checkDeleteKey ***************************************/
  private void checkDeleteKey( KeyEvent event )
  {
    // retain native text deletion inside an editor and handle table Delete as one undoable action
    if ( event.getCode() != KeyCode.DELETE || event.isAltDown()
        || event.getTarget() instanceof Node target && AbstractCellEditor.isEditorNode( target ) )
      return;

    event.consume();
    getStatus().clear();
    clearSelectedCells();
  }

  /*************************************** clearSelectedCells ************************************/
  private void clearSelectedCells()
  {
    // use the visible selection and capture initials edits before they clear availability fields
    var data = (ResourcesData) getData();
    var edits = new ArrayList<IUndoCommand>();
    var cell = getCellDrawer();
    for ( int[] area : getSelection().getAreas() )
    {
      int firstColumn = Math.max( area[0], TableAxis.FIRSTCELL );
      int firstRow = Math.max( area[1], TableAxis.FIRSTCELL );
      int lastColumn = Math.min( area[2], data.getColumnCount() - 1 );
      int lastRow = Math.min( area[3], data.getRowCount() - 1 );
      if ( firstColumn > lastColumn || firstRow > lastRow )
        continue;

      var columns = getColumnsAxis().getAllVisible( firstColumn, lastColumn );
      for ( int row : getRowsAxis().getAllVisible( firstRow, lastRow ) )
        for ( int column : columns )
        {
          cell.setIndex( this, column, row );
          if ( getCellEditor( cell ) != null && data.getValue( cell.dataColumn, cell.dataRow ) != null )
          {
            IUndoCommand edit = cell.dataColumn == FIELD.Initials.ordinal()
                ? new CommandResourceInitials( data, cell.dataRow, null )
                : new CommandSetValue( data, cell.dataColumn, cell.dataRow, null );
            if ( edit.isValid() )
              edits.add( edit );
          }
        }
    }

    addClearHistory( edits );
  }

  /*************************************** addClearHistory ***************************************/
  private void addClearHistory( List<IUndoCommand> edits )
  {
    // group changes so undo restores them in reverse order and scheduling sees only the finished edit
    getUndoStack().push( new IUndoCommand()
    {
      @Override
      public void undo()
      {
        // restore each cell in the reverse order in which it was cleared
        edits.reversed().forEach( IUndoCommand::undo );
      }

      @Override
      public void redo()
      {
        // clear each cell in the original order
        edits.forEach( IUndoCommand::redo );
      }

      @Override
      public boolean isValid()
      {
        // leave history alone when the selection did not contain anything to clear
        return !edits.isEmpty();
      }

      @Override
      public String text()
      {
        // describe the grouped deletion
        return "Deleted " + edits.size() + " cell" + ( edits.size() == 1 ? "" : "s" );
      }
    } );
  }

  /******************************************** reset ********************************************/
  @Override
  public void reset()
  {
    // reset table view to custom settings
    super.reset();
    getColumnsAxis().setNominalSize( FIELD.Available.ordinal(), 70 );
    getColumnsAxis().setNominalSize( FIELD.Cost.ordinal(), 70 );
    getColumnsAxis().setNominalSize( FIELD.Comment.ordinal(), 250 );

    // hide the reserved Unassigned row by default, keeping the normal Unhide action available
    if ( getRowsAxis().getCount() > 0 )
    {
      var reserved = new HashSetInt();
      reserved.add( 0 );
      getRowsAxis().hide( reserved );
    }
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
        // show unlimited availability for the reserved Unassigned row and format dates
        if ( dataRow == 0 && dataColumn == FIELD.Available.ordinal() )
          return "\u221E";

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
    // if cell is disabled or read-only then can't edit
    cell.getValueVisual();
    if ( cell.visual.cellBackground == Colours.CELL_DISABLED_BACKGROUND )
      return null;

    // determine editor appropriate for cell
    switch ( FIELD.values()[cell.dataColumn] )
    {
      case Initials:
        // keep the availability changes caused by activating or clearing initials in the same edit
        int row = cell.dataRow;
        EditorText editor = new EditorText()
        {
          @Override
          protected boolean commit()
          {
            // record the whole initials change on the resource table's undo stack
            return getUndoStack().push( new CommandResourceInitials( (ResourcesData) getData(), row, getValue() ) );
          }
        };
        editor.setAllowed( "^[^\\s\\[\\],]*$" );
        return editor;

      case Name, Organisation, Group, Role, Alias:
        // allow any characters except square brackets and comma
        editor = new EditorText();
        editor.setAllowed( "^[^\\[\\],]*$" );
        return editor;

      case Start, End:
        return new EditorDate();

      case Available:
        var capacity = new EditorDouble();
        capacity.setRange( 0, 99999.99 );
        capacity.setFormat( "0.00", 5, 2 );
        return capacity;

      case Calendar:
        var calendars = ( (PlanContext) getData().getUserData() ).getPlan().getCalendars();
        return new EditorChoose( calendars.toArray() );

      case Comment:
        return new EditorText();

      default:
        return null;
    }
  }

}
