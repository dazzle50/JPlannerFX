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
import java.util.Collections;
import java.util.List;

import javafx.geometry.Pos;
import rjc.jplanner.gui.PlanContext;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.resources.Resource.FIELD;
import rjc.jplanner.plan.resources.Resource.InitialsInputs;
import rjc.jplanner.plan.resources.Resources;
import rjc.table.data.IDataInsertDeleteRows;
import rjc.table.data.IDataSwapRows;
import rjc.table.data.TableData;
import rjc.table.demo.edit.EditableTableRow;
import rjc.table.view.Colours;
import rjc.table.view.cell.CellVisual;

/*************************************************************************************************/
/**************************** Table data source for showing resources ****************************/
/*************************************************************************************************/

public class ResourcesData extends TableData implements IDataSwapRows, IDataInsertDeleteRows
{
  private final Resources  m_resources;
  private final CellVisual m_disabledVisual;
  private final CellVisual m_readonlyVisual;

  /**************************************** constructor ******************************************/
  public ResourcesData( Resources resources )
  {
    // construct data model
    m_resources = resources;
    setRowCount( m_resources.size() );
    setColumnCount( FIELD.MAX.ordinal() );

    // visual for disabled & read-only cells
    m_disabledVisual = new CellVisual();
    m_disabledVisual.cellBackground = Colours.CELL_DISABLED_BACKGROUND;
    m_disabledVisual.textPaint = null;
    m_readonlyVisual = new CellVisual();
    m_readonlyVisual.cellBackground = Colours.CELL_DISABLED_BACKGROUND;
  }

  /****************************************** getValue *******************************************/
  @Override
  public Object getValue( int dataColumn, int dataRow )
  {
    // return blank for corner cell
    if ( dataRow == HEADER && dataColumn == HEADER )
      return null;

    // return column header
    if ( dataRow == HEADER )
      return FIELD.values()[dataColumn];

    // return row header
    if ( dataColumn == HEADER )
      return dataRow;

    // otherwise return value from resources array
    return m_resources.get( dataRow ).getValue( dataColumn );
  }

  /***************************************** getVisual *******************************************/
  @Override
  public CellVisual getVisual( int dataColumn, int dataRow )
  {
    // return read-only visual for special row 0 'unassigned'
    if ( dataRow == 0 )
      return m_readonlyVisual;

    // return disabled-cells-visual for non-initials field if initials is blank
    if ( dataRow > HEADER && dataColumn > FIELD.Initials.ordinal() )
      if ( m_resources.get( dataRow ).isBlank() )
        return m_disabledVisual;

    // otherwise return default cell visuals
    CellVisual visual = super.getVisual( dataColumn, dataRow );
    if ( dataRow > HEADER && dataColumn == FIELD.Comment.ordinal() )
      visual.textAlignment = Pos.CENTER_LEFT;
    else
      visual.textAlignment = Pos.CENTER;

    return visual;
  }

  /****************************************** setValue *******************************************/
  @Override
  protected String setValue( int dataColumn, int dataRow, Object newValue, boolean commit )
  {
    // validate or apply a resource edit and redraw the row after an accepted initials change
    String problem = m_resources.setValue( dataRow, dataColumn, newValue, commit );
    if ( commit && problem == null && dataColumn == FIELD.Initials.ordinal() )
      signalRowChanged( dataRow );
    return problem;
  }

  /************************************* restoreInitialsInputs ***********************************/
  public void restoreInitialsInputs( int row, Resource resource, InitialsInputs inputs )
  {
    // restore the resource's saved inputs before redrawing the affected row
    m_resources.restoreInitialsInputs( row, resource, inputs );
    signalRowChanged( row );
  }

  /****************************************** swapRows *******************************************/
  /**
   * IDataSwapRows - Swaps two rows in the data model to support row reordering/sorting.
   *
   * @param row1 data-based index of the first row
   * @param row2 data-based index of the second row
   * @return {@code true} always, as the swap cannot fail
   */
  @Override
  public boolean swapRows( int row1, int row2 )
  {
    // keep resource lookup and scheduling in sync with the model order
    if ( row1 == row2 )
      return true;

    boolean bothBlank = m_resources.get( row1 ).isBlank() && m_resources.get( row2 ).isBlank();
    Collections.swap( m_resources, row1, row2 );
    if ( bothBlank && row1 != 0 && row2 != 0 )
      return true;

    m_resources.invalidateLookup();
    if ( getUserData() instanceof PlanContext context )
      context.getPlan().scheduleInputsChanged();
    return true;
  }

  /***************************************** insertRows ******************************************/
  /**
   * IDataInsertDeleteRows - Inserts one or more rows at the specified position.
   *
   * @param insertIndex data-based index at which to insert; must be &gt;= 0
   * @param rowData     non-null list of row data; {@code null} elements receive default content
   * @return {@code true} if at least one row was inserted, {@code false} if the list is empty
   * @throws IllegalArgumentException if {@code insertIndex} is out of range or {@code rowData} is {@code null}
   */
  @Override
  public boolean insertRows( int insertIndex, List<Object> rowData )
  {
    // build the list of rows to insert, substituting defaults for null elements
    var toInsert = new ArrayList<Resource>( rowData.size() );
    for ( var data : rowData )
      toInsert.add( data == null ? new Resource() : (Resource) data );

    // insert the new rows and update row count
    m_resources.addAll( insertIndex, toInsert );
    m_resources.invalidateLookup();
    // undo can restore named resources as well as insert blank rows
    if ( getUserData() instanceof PlanContext context && toInsert.stream().anyMatch( resource -> !resource.isBlank() ) )
    {
      var plan = context.getPlan();
      if ( plan.getScheduleOutcome() != ScheduleOutcome.NONE )
        plan.resetCalculatedResults();
      plan.scheduleInputsChanged();
    }
    setRowCount( getRowCount() + toInsert.size() );

    return true;
  }

  /***************************************** deleteRows ******************************************/
  /**
   * IDataInsertDeleteRows - Deletes a contiguous range of rows from the data model.
   *
   * @param deleteIndex data-based index of the first row to delete; must be &gt;= 0
   * @param count       number of consecutive rows to delete; must be &gt; 0
   * @return a list of the deleted {@link EditableTableRow} rows, or {@code null} if the operation failed
   * @throws IllegalArgumentException if {@code deleteIndex} is out of range or {@code count} is not positive
   */
  @Override
  public List<Object> deleteRows( int deleteIndex, int count )
  {
    // snapshot the resources being removed before clearing the sublist
    var deleted = new ArrayList<Object>( m_resources.subList( deleteIndex, deleteIndex + count ) );
    if ( getUserData() instanceof PlanContext context
        && deleted.stream().anyMatch( resource -> !( (Resource) resource ).isBlank() ) )
    {
      var plan = context.getPlan();
      if ( plan.getScheduleOutcome() != ScheduleOutcome.NONE )
        plan.resetCalculatedResults();
      plan.scheduleInputsChanged();
    }
    m_resources.subList( deleteIndex, deleteIndex + count ).clear();
    m_resources.invalidateLookup();
    setRowCount( getRowCount() - count );
    return deleted;
  }

}
