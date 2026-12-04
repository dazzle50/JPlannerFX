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

package rjc.jplanner.gui.tasks;

import javafx.geometry.Rectangle2D;
import rjc.jplanner.gui.PlanContext;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.TimeSpan.Unit;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.Task.FIELD;
import rjc.jplanner.plan.tasks.TaskType;
import rjc.jplanner.plan.tasks.TaskWarning;
import rjc.table.data.types.DateTime;
import rjc.table.view.Colours;
import rjc.table.view.cell.CellDrawer;

/*************************************************************************************************/
/********************** Draws task date statuses and title collapse boxes ************************/
/*************************************************************************************************/

final class TasksCellDrawer extends CellDrawer
{
  private static final double COLLAPSE_BOX_SIZE = 11.0; // logical pixels across the summary box

  /****************************************** getText ********************************************/
  @Override
  protected String getText()
  {
    // display the task cell's input, calculated result or scheduling status
    if ( dataRow >= 0 && ( dataColumn == FIELD.End.ordinal() || dataColumn == FIELD.Duration.ordinal()
        || dataColumn == FIELD.Work.ordinal() ) && view.getData().getUserData() instanceof PlanContext context )
    {
      var data = (TasksData) view.getData();
      Task task = data.getTasks().get( dataRow );
      TaskType type = task.getTaskType();
      if ( context.getPlan().getScheduleOutcome() == ScheduleOutcome.NONE )
      {
        // a fixed period can retain targets from a previous type, but its quantities require a schedule
        if ( dataColumn != FIELD.End.ordinal() && type == TaskType.FIXED_PERIOD && !task.isBlank()
            && !data.isSummary( dataRow ) )
          return null;
      }
      else
      {
        if ( dataRow != 0 && task.isBlank() )
          return super.getText();
        if ( dataColumn == FIELD.End.ordinal() && ( data.isSummary( dataRow ) || !type.hasFixedEnd() ) )
        {
          DateTime finish = task.getDisplayEnd();
          return finish == null ? getTimingStatus() : finish.format( context.getPlan().getDateTimeFormat() );
        }
        var values = task.getCalculatedValues();
        if ( dataColumn == FIELD.Duration.ordinal() && ( data.isSummary( dataRow ) || type == TaskType.FIXED_PERIOD ) )
          return formatQuantity( values.getDuration(), values.getDurationUnit() );
        if ( dataColumn == FIELD.Work.ordinal() && ( data.isSummary( dataRow ) || type == TaskType.ASAP_FIXED_DURATION
            || type == TaskType.START_ON_DURATION || type == TaskType.FIXED_PERIOD ) )
          return formatQuantity( values.getWorkDays(), Unit.DAYS );
      }
    }
    if ( value instanceof DateTime datetime && view.getData().getUserData() instanceof PlanContext context )
      return datetime.format( context.getPlan().getDateTimeFormat() );

    return value == null ? getTimingStatus() : super.getText();
  }

  /**************************************** formatQuantity ***************************************/
  private static String formatQuantity( Double number, Unit unit )
  {
    // format a calculated quantity using the display precision for its unit
    if ( number == null )
      return null;

    // round for display like TimeSpan, using a long to handle larger calculated quantities
    int scale = unit == Unit.SECONDS ? 1 : 100;
    double rounded = Math.rint( number * scale );
    if ( rounded >= Long.MAX_VALUE )
      return number + " " + unit.abbreviation();

    long fixed = (long) rounded;
    long whole = fixed / scale;
    int fraction = (int) ( fixed % scale );
    if ( fraction == 0 )
      return whole + " " + unit.abbreviation();

    int tenths = fraction / 10;
    int hundredths = fraction % 10;
    if ( hundredths == 0 )
      return whole + "." + tenths + " " + unit.abbreviation();
    return whole + "." + tenths + hundredths + " " + unit.abbreviation();
  }

  /************************************** getScheduleTooltip *************************************/
  static String getScheduleTooltip( TasksData data, int dataColumn, int dataRow )
  {
    // explain the dates, quantities or warnings shown for the requested task cell
    if ( dataRow < 0 || dataColumn != FIELD.Start.ordinal() && dataColumn != FIELD.End.ordinal()
        && dataColumn != FIELD.Duration.ordinal() && dataColumn != FIELD.Work.ordinal()
        && dataColumn != FIELD.Deadline.ordinal() )
      return null;
    Task task = data.getTasks().get( dataRow );
    if ( dataRow != 0 && task.isBlank() )
      return null;
    var timing = task.getTiming();
    if ( dataColumn == FIELD.Start.ordinal() )
      return timing.getStartStatus();
    if ( dataColumn == FIELD.End.ordinal() )
    {
      String status = timing.getEndStatus();
      if ( !( data.getUserData() instanceof PlanContext context ) )
        return status;

      DateTime normalEnd = timing.getEnd();
      var plan = context.getPlan();
      String format = plan.getDateTimeFormat();
      if ( plan.isScheduleOutOfDate() && task.getTaskType() == TaskType.FIXED_PERIOD && !data.isSummary( dataRow ) )
      {
        // use the finish still shown on the Gantt alongside the editable end
        DateTime retainedFinish = task.getDisplayEnd();
        if ( retainedFinish != null )
          return "Entered end: " + ( normalEnd == null ? "(blank)" : normalEnd.format( format ) )
              + "\nScheduled finish (out of date): " + retainedFinish.format( format );
      }

      DateTime roundedEnd = timing.getRoundedEnd();
      if ( normalEnd == null || normalEnd.equals( roundedEnd ) || status == null && roundedEnd == null )
        return status;

      String normal = "Normal finish: " + normalEnd.format( format );
      return status == null ? normal + "\nScheduled finish: " + roundedEnd.format( format ) : status + "\n" + normal;
    }

    var values = task.getCalculatedValues();
    if ( dataColumn == FIELD.Duration.ordinal() && values.getDuration() != null )
      return "Calculated duration: " + formatQuantity( values.getDuration(), values.getDurationUnit() );
    if ( dataColumn == FIELD.Work.ordinal() && values.getWorkDays() != null )
      return "Achieved work: " + formatQuantity( values.getWorkDays(), Unit.DAYS )
          + ( task.getWarnings().contains( TaskWarning.ZERO_WORK ) ? "\nNo work was achieved during the scheduled span."
              : "" );
    if ( dataColumn == FIELD.Deadline.ordinal() && task.getWarnings().contains( TaskWarning.DEADLINE_EXCEEDED ) )
      return "Scheduled finish exceeds the deadline.";
    return null;
  }

  /*************************************** getTimingStatus ***************************************/
  String getTimingStatus()
  {
    if ( dataRow < 0 || dataColumn != FIELD.Start.ordinal() && dataColumn != FIELD.End.ordinal() )
      return null;

    var task = ( (TasksData) view.getData() ).getTasks().get( dataRow );
    if ( task.isBlank() )
      return null;

    var timing = task.getTiming();
    return dataColumn == FIELD.Start.ordinal() ? timing.getStartStatus() : timing.getEndStatus();
  }

  /*************************************** getCollapseBox ****************************************/
  Rectangle2D getCollapseBox()
  {
    // only draw a collapse box for summary tasks in the title column
    if ( dataColumn != FIELD.Title.ordinal() || dataRow <= 0 || !( (TasksData) view.getData() ).isSummary( dataRow ) )
      return null;

    double zoom = view.getZoom().get();
    double size = Math.floor( Math.min( COLLAPSE_BOX_SIZE * zoom, h - 4.0 * zoom ) );
    if ( size < 3.0 )
      return null;
    double left = x + getZoomTextInsets().getLeft() - TasksData.TITLE_CONTROL_WIDTH * zoom;
    return new Rectangle2D( Math.floor( left ), Math.floor( y + ( h - size ) / 2.0 ), size, size );
  }

  /**************************************** drawContent ******************************************/
  @Override
  protected void drawContent()
  {
    // the library's multiline text layout requires positive space after title padding
    boolean hasTextSpace = true;
    if ( dataColumn == FIELD.Title.ordinal() )
    {
      var insets = getZoomTextInsets();
      hasTextSpace = w - insets.getLeft() - insets.getRight() >= 1.0;
    }
    if ( hasTextSpace )
      super.drawContent();
    var box = getCollapseBox();
    if ( box == null )
      return;

    // the base drawer clips both the title and its box to the visible part of the cell
    gc.setStroke( Colours.CELL_BORDER.darker() );
    gc.setLineWidth( 1.0 );
    gc.strokeRect( box.getMinX() + 0.5, box.getMinY() + 0.5, box.getWidth() - 1.0, box.getHeight() - 1.0 );

    double middleX = Math.floor( box.getMinX() + box.getWidth() / 2.0 ) + 0.5;
    double middleY = Math.floor( box.getMinY() + box.getHeight() / 2.0 ) + 0.5;
    double inset = Math.max( 2.0, Math.floor( box.getWidth() / 4.0 ) );
    gc.strokeLine( box.getMinX() + inset + 0.5, middleY, box.getMaxX() - inset - 0.5, middleY );

    var visibility = ( (TasksView) view ).getRowVisibility();
    if ( visibility.isCollapsed( ( (TasksData) view.getData() ).getTasks().get( dataRow ) ) )
      gc.strokeLine( middleX, box.getMinY() + inset + 0.5, middleX, box.getMaxY() - inset - 0.5 );
  }
}
